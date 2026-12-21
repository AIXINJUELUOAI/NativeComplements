package dev.local.sunwindowdemo.features.background;

import android.accounts.AuthenticatorDescription;
import android.content.ComponentName;
import android.content.pm.ComponentInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import dev.local.sunwindowdemo.hook.bridge.Hooks;
import dev.local.sunwindowdemo.features.background.StartupControl.Path;
import java.lang.reflect.Method;
import java.util.Map;
import static dev.local.sunwindowdemo.features.background.BackgroundHost.*;

/** Gate the authenticator selected by Android for a real AccountManager session. */
final class StartupAccountAccess {
    private record Caller(int uid, boolean visible, String route) {}
    private record Session(Object cache, int user, String type, boolean expectsUi, Caller caller) {}

    private StartupAccountAccess() {}

    static void install(Hooks module, ClassLoader loader, BackgroundHost host) throws ReflectiveOperationException {
        var manager = target(loader, "accounts.AccountManagerService");
        var session = target(loader, "accounts.AccountManagerService$Session");
        var accounts = target(loader, "accounts.AccountManagerService$UserAccounts");
        var cache = target(loader, "accounts.AccountAuthenticatorCache");
        var service = type(loader, "android.content.pm.RegisteredServicesCache$ServiceInfo");
        var response = type(loader, "android.accounts.IAccountManagerResponse");
        var account = type(loader, "android.accounts.Account");
        var calls = Map.ofEntries(
                Map.entry(method(manager, "getAuthToken", void.class, response, account, String.class,
                        boolean.class, boolean.class, Bundle.class), "ACCOUNT_TOKEN"),
                Map.entry(method(manager, "getAuthTokenLabel", void.class, response, String.class, String.class), "ACCOUNT_LABEL"),
                Map.entry(method(manager, "hasFeatures", void.class, response, account, String[].class,
                        int.class, String.class), "ACCOUNT_FEATURES"),
                Map.entry(method(manager, "getAccountsByFeatures", void.class, response, String.class,
                        String[].class, String.class), "ACCOUNT_FEATURES"),
                Map.entry(method(manager, "getAccountByTypeAndFeatures", void.class, response, String.class,
                        String[].class, String.class), "ACCOUNT_FEATURES"),
                Map.entry(method(manager, "addAccount", void.class, response, String.class, String.class,
                        String[].class, boolean.class, Bundle.class), "ACCOUNT_ADD"),
                Map.entry(method(manager, "addAccountAsUser", void.class, response, String.class, String.class,
                        String[].class, boolean.class, Bundle.class, int.class), "ACCOUNT_ADD"),
                Map.entry(method(manager, "startAddAccountSession", void.class, response, String.class, String.class,
                        String[].class, boolean.class, Bundle.class), "ACCOUNT_ADD"),
                Map.entry(method(manager, "confirmCredentialsAsUser", void.class, response, account, Bundle.class,
                        boolean.class, int.class), "ACCOUNT_LOGIN"),
                Map.entry(method(manager, "updateCredentials", void.class, response, account, String.class,
                        boolean.class, Bundle.class), "ACCOUNT_LOGIN"),
                Map.entry(method(manager, "startUpdateCredentialsSession", void.class, response, account, String.class,
                        boolean.class, Bundle.class), "ACCOUNT_LOGIN"),
                Map.entry(method(manager, "finishSessionAsUser", void.class, response, Bundle.class,
                        boolean.class, Bundle.class, int.class), "ACCOUNT_LOGIN"),
                Map.entry(method(manager, "editProperties", void.class, response, String.class,
                        boolean.class), "ACCOUNT_LOGIN"),
                Map.entry(method(manager, "isCredentialsUpdateSuggested", void.class, response, account, String.class), "ACCOUNT_OTHER"),
                Map.entry(method(manager, "copyAccountToUser", void.class, response, account, int.class, int.class), "ACCOUNT_OTHER"),
                Map.entry(method(manager, "removeAccountAsUser", void.class, response, account,
                        boolean.class, int.class), "ACCOUNT_OTHER"));
        var owner = field(session, "this$0", manager);
        var sessionAccounts = field(session, "mAccounts", accounts);
        var user = field(accounts, "userId", int.class);
        var expectsUi = field(session, "mExpectActivityLaunch", boolean.class);
        var cacheField = field(manager, "mAuthenticatorCache", target(loader, "accounts.IAccountAuthenticatorCache"));
        var uid = field(service, "uid", int.class);
        var component = field(service, "componentName", ComponentName.class);
        var info = field(service, "componentInfo", ComponentInfo.class);
        var bind = method(session, "bindToAuthenticator", boolean.class, String.class);
        var dispatch = method(session, "bind", void.class);
        Method resolve;
        try {
            resolve = method(cache, "getServiceInfo", service, AuthenticatorDescription.class, int.class);
        } catch (NoSuchMethodException inherited) {
            resolve = method(type(loader, "android.content.pm.RegisteredServicesCache"), "getServiceInfo",
                    service, Object.class, int.class);
        }
        if (!module.deoptimize(bind) || !module.deoptimize(dispatch)) throw new IllegalStateException("account dispatch");
        var calling = new ThreadLocal<Caller>();
        var binding = new ThreadLocal<Session>();
        try (var group = module.group()) {
            for (var call : calls.entrySet()) {
                hook(group, call.getKey(), chain -> {
                    var previous = calling.get();
                    int sender = Binder.getCallingUid(), pid = Binder.getCallingPid();
                    calling.set(previous == null ? new Caller(sender, host.visibleCaller(sender, pid), call.getValue()) : previous);
                    try { return chain.proceed(); }
                    finally { if (previous == null) calling.remove(); else calling.set(previous); }
                });
            }
            hook(group, bind, chain -> {
                Object self = chain.getThisObject();
                var previous = binding.get();
                Object actualCache = cacheField.get(owner.get(self));
                int targetUser = user.getInt(sessionAccounts.get(self));
                if (host.startup.control.enabled(host.startup.user(targetUser)) && cache.isInstance(actualCache)) {
                    binding.set(new Session(actualCache, targetUser, (String) chain.getArg(0), expectsUi.getBoolean(self), calling.get()));
                } else {
                    binding.remove();
                }
                try { return chain.proceed(); }
                finally { if (previous == null) binding.remove(); else binding.set(previous); }
            });
            hook(group, resolve, chain -> {
                Object result = chain.proceed();
                var current = binding.get();
                if (result == null || current == null || current.cache != chain.getThisObject()
                        || (Integer) chain.getArg(1) != current.user || !(chain.getArg(0) instanceof AuthenticatorDescription description)
                        || !current.type.equals(description.type)) return result;
                var selected = (ComponentName) component.get(result);
                var details = (ComponentInfo) info.get(result);
                if (selected == null || details == null || !selected.getPackageName().equals(details.packageName)
                        || !selected.getClassName().equals(details.name) || !host.startupManaged(details.applicationInfo)
                        || uid.getInt(result) != details.applicationInfo.uid
                        || StartupUserAccess.userId(details.applicationInfo.uid) != current.user) return result;
                var caller = current.caller;
                int source = caller == null ? -1 : caller.uid;
                boolean interactive = caller != null && interaction(caller.visible, current.expectsUi, source, uid.getInt(result));
                var origin = caller == null ? StartupControl.Origin.UNKNOWN : interactive ? StartupControl.Origin.INTERACTION
                        : source == details.applicationInfo.uid ? StartupControl.Origin.SELF_START : StartupControl.Origin.ASSOCIATED_WAKE;
                var decision = host.launch(Path.ACCOUNT, details.applicationInfo, selected.flattenToString(), details.processName, origin);
                String status = switch (decision) {
                    case DENY -> "BLOCKED_OFF";
                    case ALLOW -> "ALLOWED_ON";
                    case NATIVE -> interactive ? "ALLOWED_ACCOUNT_UI" : "ALLOWED_NATIVE";
                };
                try {
                    host.recordLaunch(caller == null ? "ACCOUNT_UNKNOWN" : caller.route, status, source,
                            details.applicationInfo, selected.flattenToShortString(), details.processName, -1);
                } catch (RuntimeException ignored) { /* Diagnostic only. */ }
                // This is the original lookup for this session. Null takes the native
                // bind failure / onError / close path before any service connection is made.
                return StartupExecution.launch(decision, () -> result, null);
            });
            group.commit();
        }
        host.launchEvent("ACCOUNT_POLICY_READY");
    }

    static boolean interaction(boolean visible, boolean expectsUi, int callerUid, int targetUid) {
        return visible && (expectsUi || callerUid == targetUid || callerUid == Process.SYSTEM_UID);
    }
}
