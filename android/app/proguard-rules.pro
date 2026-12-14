# 保留本 App 的类（JSON 是手写拼的，不需要反射，但保留一下更稳妥）
-keep class com.chaoxing.todo.** { *; }

# Compose 自带 consumer rules，无需额外配置
-dontwarn kotlin.**
-dontwarn kotlinx.**
