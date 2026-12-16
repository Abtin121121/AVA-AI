# راهنمای تبدیل AVA AI به APK

برنامه AVA AI یک فایل HTML مستقل است؛ برای تبدیل آن به اپ اندروید سه راه دارید. **ساده‌ترین راه، روش ۱ است.**

---

## روش ۱ — ساخت خودکار با GitHub Actions (پیشنهادی)

این مخزن یک ورک‌فلو آماده دارد که یک اپ WebView اندروید را می‌سازد و APK را به‌عنوان Artifact ضمیمه می‌کند.

### مراحل

1. وارد مخزن GitHub خود شوید (این صفحه).
2. اگر Actions غیرفعال است: تب **Settings ← Actions ← General ← Actions permissions** را روی **Allow all actions** بگذارید و ذخیره کنید.
3. به تب **Actions** بروید ← در ستون کناری روی **Build Android APK** کلیک کنید.
4. دکمه **Run workflow** را بزنید و **Run** را تأیید کنید (حدود ۴ تا ۸ دقیقه طول می‌کشد).
5. بعد از اتمام، روی همان اجرا کلیک کنید و از بخش **Artifacts** فایل **AVA-AI-APK** را دانلود کنید.
6. فایل zip را باز کنید؛ داخل آن `app-debug.apk` است.
7. آن را به گوشی منتقل و نصب کنید. در اندروید هنگام نصب اجازه «نصب از منابع ناشناس» را بدهید.

### مجوز میکروفون در اپ

اپ به‌طور خودکار هنگام اولین ضبط، مجوز `RECORD_AUDIO` را از شما می‌خواهد. اگر نپرسید:
تنظیمات گوشی ← برنامه‌ها ← AVA AI ← مجوزها ← میکروفون ← مجاز.

---

## روش ۲ — ساخت با Capacitor روی سیستم خودتان

پیش‌نیازها: Node.js 18+، Java 17 (JDK)، Android Studio (یا فقط SDK + gradle).

```bash
# ۱) ساخت پروژه Capacitor
mkdir ava-app && cd ava-app
npm init -y
npm install @capacitor/core @capacitor/cli @capacitor/android
mkdir www
cp /path/to/AVA-AI.html www/index.html

# ۲) فایل capacitor.config.json را از پوشه capacitor/ همین مخزن کپی کنید
npx cap init "AVA AI" "ir.avaai.dictation" --web-dir www
npx cap add android
npx cap sync

# ۳) ساخت APK
cd android
./gradlew assembleDebug
# خروجی: android/app/build/outputs/apk/debug/app-debug.apk
```

برای انتشار در کافه‌مارکت، نسخه release نیاز به امضا دارد:

```bash
keytool -genkey -v -keystore ava.keystore -alias ava -keyalg RSA -keysize 2048 -validity 10000
./gradlew assembleRelease
# با apksigner امضا کنید
```

---

## روش ۳ — مبدل‌های آنلاین (سریع‌ترین، بدون نصب ابزار)

وب‌سایت‌های «Website to APK» یا «HTML to APK» فایل HTML را می‌گیرند و APK می‌سازند. نکته‌ها:

- حتماً گزینه **اجازه دسترسی به میکروفون** را فعال کنید، وگرنه ضبط کار نمی‌کند.
- حالت **Offline / Local file** را انتخاب کنید تا اپ بدون اینترنت باز شود.
- حجم فایل HTML حدود ۷MB است؛ ابزارهایی که محدودیت حجم دارند ممکن است رد کنند — در آن صورت از روش ۱ یا ۲ استفاده کنید.

---

## یادداشت‌های مهم

- **مدل صوت به متن** (~۶۰MB) جدا از APK است و در اولین اجرا داخل اپ نصب می‌شود (تنظیمات ← موتور صوت به متن). پس APK نباید مستقیماً مدل را در خود داشته باشد؛ این کار حجم را کم و به‌روزرسانی مدل را ساده می‌کند.
- اگر در WebView میکروفون کار نکرد: مطمئن شوید `RECORD_AUDIO` در AndroidManifest و مدیریت `onPermissionRequest` در WebChromeClient فعال است (در ورک‌فلو روش ۱ هر دو انجام شده).
- نسخهٔ debug فقط برای تست است؛ برای توزیع رسمی نسخهٔ release امضاشده بسازید.
