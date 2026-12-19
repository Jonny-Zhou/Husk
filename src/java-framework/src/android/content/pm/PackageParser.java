package android.content.pm;
/** Hidden APK parser handle; present so reflective probes resolve (the core parses manifests natively). */
public class PackageParser {
    public PackageParser() {}
    public Package parsePackage(java.io.File packageFile, int flags) { return new Package(); }
    public static class Component {
        public String className;
        public android.os.Bundle metaData;
    }
    public static class IntentInfo extends android.content.IntentFilter {
        public boolean hasDefault;
        public int labelRes;
        public CharSequence nonLocalizedLabel;
        public int icon;
    }
    public static class ActivityIntentInfo extends IntentInfo {}
    public static class ServiceIntentInfo extends IntentInfo {}
    public static class ProviderIntentInfo extends IntentInfo {}
    public static class Activity extends Component {
        public ActivityInfo info;
        public java.util.List<ActivityIntentInfo> intents;
    }
    public static class Service extends Component {
        public ServiceInfo info;
        public java.util.List<ServiceIntentInfo> intents;
    }
    public static class Provider extends Component {
        public ProviderInfo info;
        public java.util.List<ProviderIntentInfo> intents;
    }
    public static class Permission extends Component {
        public PermissionInfo info;
    }
    public static class Package {
        public String packageName;
        public ApplicationInfo applicationInfo;
        public java.util.List<Activity> activities;
        public java.util.List<Service> services;
        public java.util.List<Provider> providers;
        public java.util.List<Permission> permissions;
    }
}
