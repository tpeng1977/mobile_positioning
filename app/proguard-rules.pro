# ARCore 通过 JNI 与反射访问自己的类，R8 不许动它
-keep class com.google.ar.core.** { *; }
-dontwarn com.google.ar.core.**

-keepclasseswithmembernames class * {
    native <methods>;
}

# 崩溃堆栈要可读
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
