# 水印相机 V1.0 生产级 R8 混淆与资源压缩规则

# 1. 崩溃定位与包结构隐匿：保留行号便于排查，统一源文件名并移除业务包名层级
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-repackageclasses ''

# 2. 保留领域枚举常量名与反射方法（保障 DataStore 按枚举名反序列化 Enum.valueOf 稳定）
-keepclassmembers enum com.workstamp.camera.model.** {
    public static final ** *;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# 3. 保留 XML 中引用的自定义 View 构造函数（反射实例化必需）
-keepclassmembers class com.workstamp.camera.ui.camera.GridOverlayView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keepclassmembers class com.workstamp.camera.ui.preview.ZoomableImageView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keepclassmembers class com.workstamp.camera.ui.camera.ZoomTrackLayout {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# 4. 生产环境只保留 ERROR 日志：移除 v/d/i/w 调用及其消息拼接（含 Kotlin 默认参数生成的 $default 桥方法）
-assumenosideeffects class com.workstamp.camera.utils.AppLogger {
    public void v(...);
    public void d(...);
    public void i(...);
    public void w(...);
    public static void v$default(...);
    public static void d$default(...);
    public static void i$default(...);
    public static void w$default(...);
}

# 5. 保留 ViewModel 构造函数与 Lottie 反射安全
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    public <init>(...);
}
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}
