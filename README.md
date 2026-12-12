# كتاب شرائح القرآن الكريم

نسخة الويب الأصلية منشورة عبر GitHub Pages، وتطبيق Android يضمّن ملف الصفحة نفسه داخل WebView.

- الموقع: https://qzayed58-crypto.github.io/quran-slides-book/
- ملف الموقع: `site/index.html`
- ملف الصفحة المضمّن في التطبيق: `app/src/main/assets/index.html`
- خط النشر: GitHub Actions في `.github/workflows/deploy-pages.yml`
- خط بناء APK: GitHub Actions في `.github/workflows/build-android.yml`

## بناء التطبيق محليًا

```bash
./gradlew assembleDebug
```

ينتج APK قابلًا للتثبيت في:

```text
app/build/outputs/apk/debug/app-debug.apk
```

كما يرفع GitHub Actions ملف APK كـ artifact باسم `quran-slides-book-android-apk` بعد كل بناء ناجح. التطبيق يحفظ التقدم والإعدادات على الجهاز، ويحتاج إلى اتصال بالإنترنت لجلب الآيات والخطوط ومكتبة Tailwind التي تستخدمها الصفحة الأصلية.
