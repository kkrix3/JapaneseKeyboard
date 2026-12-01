package sumire.diagnostics;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import static org.objectweb.asm.Opcodes.*;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Hooks for emoji2 1.5.0, verified against the published class files before R8. */
public final class FreezeVisitor extends ClassVisitor {
    private static final String EMOJI = "androidx/emoji2/text/EmojiCompat";
    private static final String HELPERS = "androidx/emoji2/text/ConcurrencyHelpers";
    private static final String FILTER = "androidx/emoji2/viewsintegration/EmojiInputFilter";
    private static final String WATCHER = "androidx/emoji2/viewsintegration/EmojiTextWatcher";
    private static final String APP = "com/kazumaproject/markdownhelperkeyboard/";
    private static final String PROBE = "sumire/diagnostics/FreezeProbe";
    private static final String CALLBACK = "L" + EMOJI + "$InitCallback;";
    private static final String REGISTER = "(Ljava/util/concurrent/Executor;" + CALLBACK + ")V";
    private static final Map<String, Set<String>> REQUIRED = Map.of(
        EMOJI, Set.of("state", "seed", "add", "remove", "registered", "success", "failed",
            "successDetached", "failedDetached", "successBegin", "failedBegin", "successEnd", "failedEnd"),
        EMOJI + "$Config", Set.of("configRegistered"),
        EMOJI + "$InitWithExecutor", Set.of("deliveredSuccess", "deliveredFailure"),
        HELPERS, Set.of("mainExecutor"), FILTER, Set.of("filter"), WATCHER, Set.of("watcher"),
        APP + "ime_service/IMEService", Set.of("ime", "settingsRequest"),
        APP + "setting_activity/MainActivity", Set.of("settings", "settingsIntent"));
    private final String owner;
    private final Set<String> found = new HashSet<>();

    public static boolean supports(String owner) { return REQUIRED.containsKey(owner); }

    public FreezeVisitor(String owner, ClassVisitor next) {
        super(ASM9, next);
        this.owner = owner;
    }

    @Override public void visitEnd() {
        Set<String> missing = new HashSet<>(REQUIRED.get(owner));
        missing.removeAll(found);
        if (!missing.isEmpty()) throw new IllegalStateException("Missing freeze probes in " + owner + ": " + missing);
        super.visitEnd();
    }

    @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exceptions) {
        MethodVisitor next = super.visitMethod(access, name, desc, sig, exceptions);
        boolean success = owner.equals(EMOJI) && name.equals("onMetadataLoadSuccess");
        boolean failure = owner.equals(EMOJI) && name.equals("onMetadataLoadFailed");
        String batch = success ? "success" : "failed";
        return new MethodVisitor(ASM9, next) {
            boolean normalUnlockSeen;

            void hook(String id, String method, String descriptor) {
                found.add(id);
                mv.visitMethodInsn(INVOKESTATIC, PROBE, method, descriptor, false);
            }

            @Override public void visitCode() {
                super.visitCode();
                if (owner.equals(EMOJI) && name.equals("registerInitCallback") && desc.equals(REGISTER))
                    hook("registered", "registered", "()V");
                if (owner.equals(EMOJI + "$Config") && name.equals("registerInitCallback") && desc.equals(REGISTER.replace(")V", ")L" + EMOJI + "$Config;")))
                    hook("configRegistered", "configRegistered", "()V");
                if (owner.equals(EMOJI + "$InitWithExecutor") && name.startsWith("lambda$dispatch"))
                    hook(name.contains("Initialized") ? "deliveredSuccess" : "deliveredFailure", "deliveryStarted", "()V");
                if (success || failure) hook(batch, batch, "()V");
                if (owner.endsWith("/IMEService") && name.equals("onWindowShown")) lifecycle("ime");
                if (owner.endsWith("/IMEService") && name.equals("launchSettingsActivity")) lifecycle("settingsRequest");
                if (owner.endsWith("/MainActivity") && name.equals("onCreate") && desc.equals("(Landroid/os/Bundle;)V"))
                    lifecycle("settings");
                if (owner.endsWith("/MainActivity") && name.equals("onNewIntent") && desc.equals("(Landroid/content/Intent;)V"))
                    lifecycle("settingsIntent");
            }

            void lifecycle(String id) {
                mv.visitVarInsn(ALOAD, 0);
                hook(id, id, "(Landroid/content/Context;)V");
            }

            @Override public void visitFieldInsn(int op, String cls, String field, String type) {
                super.visitFieldInsn(op, cls, field, type);
                if (op == PUTFIELD && cls.equals(EMOJI) && field.equals("mLoadState")) {
                    mv.visitVarInsn(ALOAD, 0);
                    mv.visitFieldInsn(GETFIELD, EMOJI, field, type);
                    hook("state", "state", "(I)V");
                }
            }

            @Override public void visitMethodInsn(int op, String cls, String method, String type, boolean itf) {
                if (owner.equals(HELPERS) && name.equals("mainThreadExecutor") && method.equals("convertHandlerToExecutor")) {
                    hook("mainExecutor", "mainExecutor", type);
                    return;
                }
                if (cls.equals(EMOJI) && method.equals("registerInitCallback") && type.equals("(" + CALLBACK + ")V")) {
                    if (owner.equals(FILTER)) {
                        mv.visitVarInsn(ALOAD, 0);
                        mv.visitFieldInsn(GETFIELD, FILTER, "mTextView", "Landroid/widget/TextView;");
                        hook("filter", "filterRegistration", "(Landroid/view/View;)V");
                    } else if (owner.equals(WATCHER)) hook("watcher", "watcherRegistration", "()V");
                }
                if ((success || failure) && cls.equals("java/util/Set") && method.equals("clear")) {
                    mv.visitInsn(DUP);
                    mv.visitMethodInsn(INVOKEINTERFACE, cls, "size", "()I", true);
                    hook(batch + "Detached", "detach", "(I)V");
                }
                super.visitMethodInsn(op, cls, method, type, itf);
                if ((success || failure) && !normalUnlockSeen && cls.equals("java/util/concurrent/locks/Lock") && method.equals("unlock")) {
                    normalUnlockSeen = true;
                    hook(batch + "Begin", "dispatchBegin", "()V");
                }
                if (owner.equals(EMOJI) && cls.equals("java/util/Set") &&
                    (method.equals("add") || method.equals("addAll") || method.equals("remove") || method.equals("clear"))) {
                    // The actual set is read while the original write lock is still held.
                    mv.visitVarInsn(ALOAD, 0);
                    mv.visitFieldInsn(GETFIELD, EMOJI, "mInitCallbacks", "Ljava/util/Set;");
                    mv.visitMethodInsn(INVOKEINTERFACE, cls, "size", "()I", true);
                    hook(method.equals("addAll") ? "seed" : method, "pending", "(I)V");
                }
            }

            @Override public void visitInsn(int op) {
                if ((success || failure) && op == RETURN) hook(batch + "End", "dispatchEnd", "()V");
                super.visitInsn(op);
            }
        };
    }
}
