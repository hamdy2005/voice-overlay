# البناء والتوقيع

1. افتح مجلد android في Android Studio، أو شغّل ./gradlew assembleRelease من سطر الأوامر.
2. JDK 17 مطلوب (AGP 8.5.2 وGradle 8.7).
3. عنوان LiveKit متحطوط في BuildConfig.LIVEKIT_URL. سيرفر التوكن بيتظبط في
   BuildConfig.TOKEN_ENDPOINT (شوف TOKEN-ENDPOINT.md).
4. ابنِ نسخة release ووقّعها بمفتاحك انت.
5. لو البناء شكا من duplicate classes في org.webrtc، شيل سطر io.github.webrtc-sdk من
   app/build.gradle.kts (مسار الـmesh الاحتياطي) وسيب WebRTC اللي جاي مع LiveKit.
