package com.jasongzy.mirecorderenhancer;

import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.Reference;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static com.jasongzy.mirecorderenhancer.DexIndex.instructions;
import static com.jasongzy.mirecorderenhancer.DexIndex.one;
import static com.jasongzy.mirecorderenhancer.DexIndex.reference;
import static com.jasongzy.mirecorderenhancer.DexIndex.require;
import static com.jasongzy.mirecorderenhancer.DexIndex.signature;
import static com.jasongzy.mirecorderenhancer.DexIndex.type;

final class AsrMatcher {
    private static final String SELECT = "chooseRecognitionLanguages: ";
    private static final String LOOKUP = "get recognize type fail";
    static final Set<String> LITERALS = Set.of(SELECT, LOOKUP);
    static final String TASK = "Lcom/android/soundrecorder/newrecognize/AsrTask;";
    static final String ACTIVITY = "Lcom/android/soundrecorder/RecordPreviewActivity;";
    private static final String RECORD = "Lcom/android/soundrecorder/RecordFileInfo;";
    private static final String STRING = "Ljava/lang/String;";
    private static final String CONTEXT = "Landroid/content/Context;";

    private AsrMatcher() {}

    static Map<String, String> match(DexIndex dex) {
        try {
            return resolve(dex);
        } catch (IllegalStateException missingOrAmbiguous) {
            return Map.of();
        }
    }

    private static Map<String, String> resolve(DexIndex dex) {
        List<Instruction> code = instructions(one(dex.usingString(SELECT), m -> true));
        MethodReference enqueue = one(calls(code), m -> signature(m, "V", TASK));
        String service = enqueue.getDefiningClass();
        require(type(dex, service).getInterfaces().contains("Landroid/os/IInterface;"));
        Method activityService = one(type(dex, ACTIVITY).getMethods(), m -> signature(m, service)
                && Modifier.isPublic(m.getAccessFlags()) && !Modifier.isStatic(m.getAccessFlags()));
        Map<String, String> out = new HashMap<>();
        out.put("asr.service", service);
        out.put("asr.serviceGetter", activityService.getName());
        out.put("asr.enqueue", enqueue.getName());
        String reload = matchReload(dex, type(dex, service));
        if (reload != null) out.put("asr.reload", reload);

        int languageValue = matchLanguages(dex, code, out);
        matchTask(dex, code, enqueue, languageValue, out);
        return out;
    }

    private static String matchReload(DexIndex dex, ClassDef api) {
        if (dex.classDef(CancellationMatcher.SERVICE) == null) return null;
        Set<String> methods = new HashSet<>();
        for (Method method : api.getVirtualMethods()) if (signature(method, "V")) methods.add(method.getName());
        Set<String> matches = new HashSet<>();
        for (String owner : CancellationMatcher.serviceComponents(dex)) {
            for (Method method : type(dex, owner).getVirtualMethods()) {
                if (signature(method, "V") && methods.contains(method.getName())
                        && CancellationMatcher.sendsTaskMessage(instructions(method), "LOAD_ASR_TASKS", -1)) {
                    matches.add(method.getName());
                }
            }
        }
        return matches.size() == 1 ? matches.iterator().next() : null;
    }

    private static int matchLanguages(DexIndex dex, List<Instruction> code, Map<String, String> out) {
        MethodReference types = one(calls(code), m -> listGetter(m) && dex.classDef(m.getDefiningClass()) != null);
        int typesAt = index(code, i -> types.equals(reference(i)));
        require(typesAt + 6 < code.size() && code.get(typesAt).getOpcode() == Opcode.INVOKE_STATIC
                && code.get(typesAt + 1).getOpcode() == Opcode.MOVE_RESULT_OBJECT
                && reference(code.get(typesAt + 2)) instanceof MethodReference get && get.getName().equals("get")
                && signature(get, "Ljava/lang/Object;", "I")
                && code.get(typesAt + 3).getOpcode() == Opcode.MOVE_RESULT_OBJECT
                && code.get(typesAt + 4).getOpcode() == Opcode.CHECK_CAST
                && reference(code.get(typesAt + 5)) instanceof MethodReference intValue
                && intValue.getDefiningClass().equals("Ljava/lang/Integer;") && intValue.getName().equals("intValue")
                && code.get(typesAt + 6).getOpcode() == Opcode.MOVE_RESULT);
        Method labels = one(type(dex, types.getDefiningClass()).getMethods(), m -> listGetter(m)
                && Modifier.isStatic(m.getAccessFlags()) && calls(instructions(m)).stream().anyMatch(call ->
                call.getDefiningClass().equals("Landroid/content/res/Resources;") && call.getName().equals("getStringArray")));
        out.put("asr.languages", types.getDefiningClass());
        out.put("asr.labels", labels.getName());
        out.put("asr.types", types.getName());
        return ((OneRegisterInstruction) code.get(typesAt + 6)).getRegisterA();
    }

    private static void matchTask(DexIndex dex, List<Instruction> code, MethodReference enqueue,
            int languageValue, Map<String, String> out) {
        int enqueueAt = index(code, i -> enqueue.equals(reference(i)));
        List<Instruction> beforeEnqueue = code.subList(0, enqueueAt);
        MethodReference factory = one(calls(beforeEnqueue), m -> m.getReturnType().equals(TASK)
                || (m.getDefiningClass().equals(TASK) && m.getName().equals("<init>")));
        boolean builder = factory.getReturnType().equals(TASK);
        int factoryAt = index(beforeEnqueue, i -> factory.equals(reference(i)));
        require(code.get(enqueueAt).getOpcode() == Opcode.INVOKE_INTERFACE
                && code.get(enqueueAt) instanceof FiveRegisterInstruction);
        int taskArg = ((FiveRegisterInstruction) code.get(enqueueAt)).getRegisterD();
        if (builder) {
            require(factoryAt + 2 == enqueueAt && code.get(factoryAt + 1).getOpcode() == Opcode.MOVE_RESULT_OBJECT
                    && ((OneRegisterInstruction) code.get(factoryAt + 1)).getRegisterA() == taskArg);
        } else {
            require(factoryAt + 1 == enqueueAt && code.get(factoryAt).getOpcode() == Opcode.INVOKE_DIRECT
                    && code.get(factoryAt) instanceof FiveRegisterInstruction r && r.getRegisterC() == taskArg);
        }
        String config;
        if (builder) {
            require(factory.getParameterTypes().isEmpty());
            config = factory.getDefiningClass();
            out.put("asr.build", factory.getName());
        } else {
            require(factory.getParameterTypes().size() == 1);
            config = factory.getParameterTypes().get(0).toString();
        }
        out.put("asr.config", config);
        int init = index(beforeEnqueue, i -> reference(i) instanceof MethodReference m
                && config.equals(m.getDefiningClass()) && m.getName().equals("<init>"));
        Instruction constructor = beforeEnqueue.get(init);
        MethodReference ctor = (MethodReference) reference(constructor);
        if (!signature(ctor, "V")) {
            require(signature(ctor, "V", "I") && constructor instanceof FiveRegisterInstruction);
            int arg = ((FiveRegisterInstruction) constructor).getRegisterD();
            Instruction literal = lastWrite(beforeEnqueue, init, arg);
            require(literal instanceof NarrowLiteralInstruction && literal.getOpcode().name.startsWith("const"));
            out.put("asr.constructorArg", Integer.toString(((NarrowLiteralInstruction) literal).getNarrowLiteral()));
        }
        List<Instruction> assignment = beforeEnqueue.subList(init + 1, beforeEnqueue.size());
        out.put("asr.path", assignmentFromGetter(assignment, config, "getFilePath", builder));
        out.put("asr.sha1", assignmentFromGetter(assignment, config, "getSha1", builder));
        require(!out.get("asr.path").equals(out.get("asr.sha1")));
        Instruction language = one(assignment, i -> builder
                ? i instanceof FiveRegisterInstruction && reference(i) instanceof MethodReference m
                        && m.getDefiningClass().equals(config) && signature(m, config, "I")
                : i.getOpcode() == Opcode.IPUT && reference(i) instanceof FieldReference f
                        && f.getDefiningClass().equals(config) && f.getType().equals("I"));
        int languageReg = builder ? ((FiveRegisterInstruction) language).getRegisterD()
                : ((TwoRegisterInstruction) language).getRegisterA();
        require(languageReg == languageValue);
        out.put("asr.language", builder ? ((MethodReference) reference(language)).getName()
                : ((FieldReference) reference(language)).getName());
        if (assignment.stream().anyMatch(i -> i.getOpcode() == Opcode.IPUT_BOOLEAN)) {
            matchRetry(dex, beforeEnqueue, assignment, config, out);
        }
    }

    private static void matchRetry(DexIndex dex, List<Instruction> beforeEnqueue, List<Instruction> assignment,
            String config, Map<String, String> out) {
        Instruction flag = one(assignment, i -> i.getOpcode() == Opcode.IPUT_BOOLEAN);
        FieldReference f = (FieldReference) reference(flag);
        require(config.equals(f.getDefiningClass()));
        int flagIndex = index(beforeEnqueue, i -> i == flag);
        Instruction flagValue = lastWrite(beforeEnqueue, flagIndex, ((TwoRegisterInstruction) flag).getRegisterA());
        require(flagValue.getOpcode() == Opcode.MOVE_RESULT);
        int resultIndex = beforeEnqueue.indexOf(flagValue);
        require(resultIndex > 0);
        Reference source = reference(beforeEnqueue.get(resultIndex - 1));
        require(source instanceof MethodReference m && signature(m, "Z", RECORD));
        MethodReference predicate = (MethodReference) source;
        Method definition = one(type(dex, predicate.getDefiningClass()).getMethods(), predicate::equals);
        List<Instruction> check = instructions(definition);
        Method lookup = one(dex.usingString(LOOKUP), m -> calls(check).contains(m));
        require(lookup.getParameterTypes().equals(List.of(CONTEXT, STRING)));
        int n = index(check, i -> lookup.equals(reference(i)));
        // The native predicate is lookup(context, sha1).recognizeType != -1.
        require(n + 9 == check.size() && check.get(n).getOpcode() == Opcode.INVOKE_STATIC
                && check.get(n + 1).getOpcode() == Opcode.MOVE_RESULT_OBJECT && check.get(n + 2).getOpcode() == Opcode.IGET
                && check.get(n + 3) instanceof NarrowLiteralInstruction minusOne && minusOne.getNarrowLiteral() == -1
                && check.get(n + 4).getOpcode() == Opcode.IF_EQ
                && check.get(n + 5) instanceof NarrowLiteralInstruction yes && yes.getNarrowLiteral() == 1
                && check.get(n + 6).getOpcode() == Opcode.GOTO
                && check.get(n + 7) instanceof NarrowLiteralInstruction no && no.getNarrowLiteral() == 0
                && check.get(n + 8).getOpcode() == Opcode.RETURN);
        FieldReference result = (FieldReference) reference(check.get(n + 2));
        require("I".equals(result.getType()) && result.getDefiningClass().equals(lookup.getReturnType()));
        out.put("asr.retryFlag", f.getName());
        out.put("asr.lookupOwner", lookup.getDefiningClass());
        out.put("asr.lookup", lookup.getName());
        out.put("asr.resultType", result.getName());
    }

    private static String assignmentFromGetter(List<Instruction> code, String config, String getter, boolean builder) {
        int at = index(code, i -> reference(i) instanceof MethodReference m && RECORD.equals(m.getDefiningClass())
                && m.getName().equals(getter) && signature(m, STRING));
        require(at + 2 < code.size() && code.get(at + 1).getOpcode() == Opcode.MOVE_RESULT_OBJECT);
        int value = ((OneRegisterInstruction) code.get(at + 1)).getRegisterA();
        Instruction store = code.get(at + 2);
        if (builder) {
            require(store instanceof FiveRegisterInstruction r && r.getRegisterD() == value
                    && reference(store) instanceof MethodReference m && config.equals(m.getDefiningClass()) && signature(m, config, STRING));
            return ((MethodReference) reference(store)).getName();
        }
        require(store.getOpcode() == Opcode.IPUT_OBJECT && ((TwoRegisterInstruction) store).getRegisterA() == value
                && reference(store) instanceof FieldReference f && config.equals(f.getDefiningClass()));
        return ((FieldReference) reference(store)).getName();
    }

    private static boolean listGetter(MethodReference m) {
        return signature(m, "Ljava/util/List;") || signature(m, "Ljava/util/ArrayList;");
    }

    private static Instruction lastWrite(List<Instruction> code, int end, int register) {
        for (int i = end - 1; i >= 0; i--) {
            Instruction instruction = code.get(i);
            if (instruction.getOpcode().setsRegister() && instruction instanceof OneRegisterInstruction r
                    && r.getRegisterA() == register) return instruction;
        }
        throw new IllegalStateException();
    }

    private static int index(List<Instruction> code, Predicate<Instruction> match) {
        return code.indexOf(one(code, match));
    }

    private static List<MethodReference> calls(List<Instruction> code) {
        List<MethodReference> calls = new ArrayList<>();
        for (Instruction i : code) if (reference(i) instanceof MethodReference m) calls.add(m);
        return calls;
    }
}
