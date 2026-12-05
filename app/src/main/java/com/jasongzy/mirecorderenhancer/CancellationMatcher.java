package com.jasongzy.mirecorderenhancer;

import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.TypeReference;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.jasongzy.mirecorderenhancer.AsrMatcher.TASK;
import static com.jasongzy.mirecorderenhancer.DexIndex.instructions;
import static com.jasongzy.mirecorderenhancer.DexIndex.one;
import static com.jasongzy.mirecorderenhancer.DexIndex.reference;
import static com.jasongzy.mirecorderenhancer.DexIndex.require;
import static com.jasongzy.mirecorderenhancer.DexIndex.type;

final class CancellationMatcher {
    private static final String STOP = "停止当前正在转录的任务";
    private static final String LOAD = "load asr task list";
    static final Set<String> LITERALS = Set.of(STOP, LOAD);
    static final String SERVICE = "Lcom/android/soundrecorder/newrecognize/service/AsrService;";

    private CancellationMatcher() {}

    static Map<String, String> match(DexIndex dex) {
        try {
            Method stop = one(dex.usingString(STOP), m -> true);
            Method dispatch = one(dex.usingString(LOAD), m -> true);
            String handler = dispatch.getDefiningClass();
            require("Landroid/os/Handler;".equals(type(dex, handler).getSuperclass()));
            var handlerField = one(type(dex, SERVICE).getInstanceFields(), f -> f.getType().equals(handler));
            verifyMessages(dex);
            var inStop = instructions(stop).stream().map(DexIndex::reference).filter(FieldReference.class::isInstance)
                    .map(FieldReference.class::cast).collect(Collectors.toSet());
            var queue = one(inStop, f -> f.getType().equals("Ljava/util/concurrent/LinkedBlockingQueue;"));
            String manager = queue.getDefiningClass();
            var current = one(inStop, f -> f.getDefiningClass().equals(manager) && f.getType().equals(TASK));
            Set<FieldReference> managers = new HashSet<>();
            for (var instruction : instructions(dispatch)) {
                if (instruction.getOpcode() == Opcode.SGET_OBJECT && reference(instruction) instanceof FieldReference f
                        && f.getType().equals(manager)) managers.add(f);
                if (instruction.getOpcode() == Opcode.INVOKE_STATIC && reference(instruction) instanceof MethodReference m
                        && m.getReturnType().equals(manager) && m.getParameterTypes().isEmpty()) {
                    FieldReference f = singleton(dex, m, manager, new HashSet<>());
                    if (f != null) managers.add(f);
                }
            }
            var singleton = one(managers, f -> true);
            // The host serializes path, external URI, language, state, confidence and SHA-1 in this order.
            var parcel = instructions(one(type(dex, TASK).getMethods(), m -> m.getName().equals("writeToParcel")));
            List<String> types = List.of("Ljava/lang/String;", "Landroid/net/Uri;", "I", "I", "F", "Ljava/lang/String;");
            List<String> writes = List.of("writeString", "writeParcelable", "writeInt", "writeInt", "writeFloat", "writeString");
            require(parcel.size() >= types.size() * 2);
            var fields = new FieldReference[types.size()];
            for (int i = 0; i < fields.length; i++) {
                var read = parcel.get(2 * i);
                var write = parcel.get(2 * i + 1);
                require(read instanceof TwoRegisterInstruction && reference(read) instanceof FieldReference f
                        && f.getDefiningClass().equals(TASK) && f.getType().equals(types.get(i))
                        && write instanceof FiveRegisterInstruction call
                        && call.getRegisterD() == ((TwoRegisterInstruction) read).getRegisterA()
                        && reference(write) instanceof MethodReference m && m.getDefiningClass().equals("Landroid/os/Parcel;")
                        && m.getName().equals(writes.get(i)));
                fields[i] = (FieldReference) reference(read);
            }
            Map<String, String> out = new HashMap<>();
            out.put("cancel.handler", handlerField.getName());
            out.put("cancel.owner", singleton.getDefiningClass());
            out.put("cancel.manager", singleton.getName());
            out.put("cancel.queue", queue.getName());
            out.put("cancel.current", current.getName());
            out.put("cancel.uri", fields[1].getName());
            out.put("cancel.state", fields[3].getName());
            out.put("cancel.hash", fields[5].getName());
            return out;
        } catch (IllegalStateException unavailable) {
            return Map.of();
        }
    }

    static Set<String> serviceComponents(DexIndex dex) {
        Set<String> allocated = new HashSet<>();
        for (var method : type(dex, SERVICE).getDirectMethods()) {
            if (!method.getName().equals("<init>")) continue;
            for (var i : instructions(method)) {
                if (i.getOpcode() == Opcode.NEW_INSTANCE && reference(i) instanceof TypeReference t
                        && dex.classDef(t.getType()) != null) allocated.add(t.getType());
            }
        }
        return allocated;
    }

    private static void verifyMessages(DexIndex dex) {
        one(serviceComponents(dex), owner -> {
            boolean stop = false;
            boolean load = false;
            for (var m : type(dex, owner).getMethods()) {
                if (!m.getReturnType().equals("V")) continue;
                var instructions = instructions(m);
                if (m.getParameterTypes().equals(List.of("Ljava/lang/String;")) && m.getImplementation() != null) {
                    stop |= sendsTaskMessage(instructions, "STOP_ASR_TASK", m.getImplementation().getRegisterCount() - 1);
                }
                if (m.getParameterTypes().isEmpty() && sendsTaskMessage(instructions, "LOAD_ASR_TASKS", -1)) load = true;
            }
            return stop && load;
        });
    }

    static boolean sendsTaskMessage(List<Instruction> code, String type, int hashArgument) {
        String enumType = "Lcom/android/soundrecorder/newrecognize/service/AsrServiceHandlerMsgType;";
        if (code.isEmpty() || code.get(code.size() - 1).getOpcode() != Opcode.RETURN_VOID) return false;
        for (int i = 0; i + 3 < code.size(); i++) {
            Instruction read = code.get(i);
            if (read.getOpcode() != Opcode.SGET_OBJECT || !(reference(read) instanceof FieldReference field)
                    || !field.getDefiningClass().equals(enumType) || !field.getName().equals(type)
                    || code.get(i + 1).getOpcode() != Opcode.INVOKE_VIRTUAL
                    || !(code.get(i + 1) instanceof FiveRegisterInstruction ordinal)
                    || ordinal.getRegisterC() != ((OneRegisterInstruction) read).getRegisterA()
                    || !(reference(ordinal) instanceof MethodReference method) || !method.getName().equals("ordinal")
                    || !method.getDefiningClass().equals("Ljava/lang/Enum;")
                    || code.get(i + 2).getOpcode() != Opcode.MOVE_RESULT) continue;
            int value = ((OneRegisterInstruction) code.get(i + 2)).getRegisterA();
            if (hashArgument < 0) return i + 5 == code.size() && sends(code.get(i + 3), "sendEmptyMessage", value);

            if (i + 4 >= code.size() || !storesMessageField(code.get(i + 3), Opcode.IPUT, "what", value)
                    || !storesMessageField(code.get(i + 4), Opcode.IPUT_OBJECT, "obj", hashArgument)) return false;
            int message = ((TwoRegisterInstruction) code.get(i + 3)).getRegisterB();
            if (((TwoRegisterInstruction) code.get(i + 4)).getRegisterB() != message) return false;
            for (int j = i + 5; j < code.size(); j++) {
                Instruction instruction = code.get(j);
                if (sends(instruction, "sendMessage", message)) return j + 2 == code.size();
                // Some binders fetch the service handler through a synthetic accessor.
                if (instruction.getOpcode() != Opcode.IGET_OBJECT && instruction.getOpcode() != Opcode.INVOKE_STATIC
                        && instruction.getOpcode() != Opcode.MOVE_RESULT_OBJECT) return false;
                if (instruction.getOpcode().setsRegister()
                        && ((OneRegisterInstruction) instruction).getRegisterA() == message) return false;
            }
        }
        return false;
    }

    private static boolean storesMessageField(Instruction instruction, Opcode opcode, String name, int value) {
        return instruction.getOpcode() == opcode && instruction instanceof TwoRegisterInstruction store
                && store.getRegisterA() == value && reference(instruction) instanceof FieldReference field
                && field.getDefiningClass().equals("Landroid/os/Message;") && field.getName().equals(name);
    }

    private static boolean sends(Instruction instruction, String name, int argument) {
        return instruction.getOpcode() == Opcode.INVOKE_VIRTUAL && instruction instanceof FiveRegisterInstruction call
                && call.getRegisterCount() == 2 && call.getRegisterD() == argument
                && reference(instruction) instanceof MethodReference method && method.getDefiningClass().equals("Landroid/os/Handler;")
                && method.getName().equals(name);
    }

    private static FieldReference singleton(DexIndex dex, MethodReference getter, String manager, Set<MethodReference> seen) {
        if (!seen.add(getter)) return null;
        var body = instructions(one(type(dex, getter.getDefiningClass()).getMethods(), getter::equals));
        if (body.size() == 2 && body.get(0).getOpcode() == Opcode.SGET_OBJECT && body.get(1).getOpcode() == Opcode.RETURN_OBJECT
                && reference(body.get(0)) instanceof FieldReference f && f.getType().equals(manager)) return f;
        if (body.size() == 3 && body.get(0).getOpcode() == Opcode.INVOKE_STATIC
                && body.get(1).getOpcode() == Opcode.MOVE_RESULT_OBJECT && body.get(2).getOpcode() == Opcode.RETURN_OBJECT
                && reference(body.get(0)) instanceof MethodReference forward && forward.getParameterTypes().isEmpty()
                && forward.getReturnType().equals(manager)) return singleton(dex, forward, manager, seen);
        return null;
    }
}
