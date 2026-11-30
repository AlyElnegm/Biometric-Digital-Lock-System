# Digital Lock

A two-factor biometric smart door lock system combining an **ATmega32 microcontroller** with a custom **Kotlin Android app** (`com.aly.digitallock`). The system enforces physical keypad connection approval, on-device **82-dimensional MFCC + pitch voiceprint authentication**, encrypted UART command handshakes over **HC-06 Bluetooth**, and a 30-second keypad PIN verification window.

![Digital Lock Proteus Schematic](hardware/schematic.png)

🎥 **Full Hardware, Simulation & Code Walkthrough:** [Watch on YouTube](https://youtu.be/5-6Tlw8L4KU)

## Features

* **Two-Factor Authentication Flow:**

  1. **Physical Connection Approval:** Connecting via Bluetooth sends `HELLO` to the ATmega32, requiring a physical press of **`A`** (Accept) or **`B`** (Deny) on the $4 \times 4$ keypad before any commands are accepted.

  2. **On-Device Voice Biometrics:** Captures $2.5\text{ s}$ of $16\text{ kHz}$ mono audio, extracts an L2-normalized **82-dimensional voiceprint** (20 MFCC means, 20 standard deviations, 20 delta means, 20 delta standard deviations, plus fundamental pitch mean and standard deviation), and compares it via cosine similarity against an admin-enrolled master voiceprint (default threshold: `88%`).

  3. **Timed Keypad PIN Entry:** Upon voice match, the app transmits `AUTH_KEY`, unlocking the keypad for **30 seconds** ($3000 \times 10\text{ ms}$) to enter the 4-digit PIN followed by `#` (`*` acts as backspace, `B` revokes the session).

* **Admin-Protected Voice Enrollment:** Gates voiceprint enrollment (3 averaged samples) and threshold tuning (`75%–96%`) behind Android `KeyguardManager` device credentials (fingerprint, PIN, or pattern).

* **Intrusion & Tamper Protection:** Triggers an audiovisual siren (`ALARM_ACTIVE` — rapid Red LED strobe and active buzzer alarm) after **3 wrong keypad PIN attempts** or **10 failed voice verification checks**, requiring a physical **Master Reset** press (`PB4`) on the hardware to clear.

## Hardware Components

* **ATmega32 Microcontroller** ($1\text{ MHz}$ internal RC oscillator)

* **HC-06 Bluetooth Module** ($9600\text{ baud}$ UART, with $1\text{ k}\Omega$ / $2\text{ k}\Omega$ voltage divider on `RXD`)

* $16 \times 2$ **Character LCD with PCF8574** $I^2C$ **Backpack** (`0x27` slave address)

* $4 \times 4$ **Matrix Keypad**

* **SG90 Micro Servo Motor** (Timer1 $50\text{ Hz}$ Fast PWM lock actuator)

* **Active Buzzer & Status LEDs** (Red, Yellow, Green with $330\text{ }\Omega$ current-limiting resistors)

* **Tactile Push Button** (Hardware Master Reset)

* $470\text{ }\mu\text{F} - 1000\text{ }\mu\text{F}$ **Decoupling Capacitor**, Breadboard & Jumper Wires

## Pinout & Connections

| Component / Signal | ATmega32 Pin | Notes | 
| ----- | ----- | ----- | 
| **Keypad Rows (`R1–R4`)** | `PA0 – PA3` | Digital outputs (active-LOW row scan) | 
| **Keypad Columns (`C1–C4`)** | `PA4 – PA7` | Digital inputs with internal pull-ups enabled | 
| **Active Buzzer** | `PB0` | Digital output (auditory feedback & alarm siren) | 
| **Red Status LED** | `PB1` | Digital output ($330\text{ }\Omega$ resistor) — Locked / Waiting / Alarm | 
| **Yellow Status LED** | `PB2` | Digital output ($330\text{ }\Omega$ resistor) — Blinks on request; solid when voice verified | 
| **Green Status LED** | `PB3` | Digital output ($330\text{ }\Omega$ resistor) — Door unlocked | 
| **Master Reset Button** | `PB4` | Digital input with internal pull-up (active-LOW to `GND`) | 
| $I^2C$ **LCD (`SCL` / `SDA`)** | `PC0` / `PC1` | Hardware TWI bus to `PCF8574` (`0x27`) | 
| **HC-06 `TXD`** $\rightarrow$ **MCU `RXD`** | `PD0` | $9600\text{ baud}$ UART receive | 
| **MCU `TXD`** $\rightarrow$ **HC-06 `RXD`** | `PD1` | $9600\text{ baud}$ UART transmit via $1\text{ k}\Omega$ **+** $2\text{ k}\Omega$ **voltage divider** ($5\text{V} \rightarrow 3.3\text{V}$) | 
| **Servo Motor PWM Signal** | `PD5` (`OC1A`) | Timer1 Fast PWM ($50\text{ Hz}$, $1.0\text{ ms}$ lock / $2.0\text{ ms}$ unlock) | 

> **Hardware Note:** Place a $470\text{ }\mu\text{F} - 1000\text{ }\mu\text{F}$ electrolytic capacitor across $+5\text{V}$ and `GND` near the servo motor (or power the servo from a dedicated $5\text{V}$ supply sharing a common `GND`) to prevent voltage dips during actuation.

## UART Serial Protocol

Communication runs at $9600\text{ baud}$ **(8N1)** over Bluetooth SPP (`00001101-0000-1000-8000-00805F9B34FB`):

| Direction | Message | Description | 
| ----- | ----- | ----- | 
| App $\rightarrow$ MCU | `HELLO` | Requests session approval on the hardware keypad | 
| MCU $\rightarrow$ App | `CONN_OK` / `CONN_DENIED` | Sent when user presses `A` (Accept) or `B` (Deny) | 
| App $\rightarrow$ MCU | `<AUTH_KEY>` | Unlocks the keypad for 30 seconds after a valid voiceprint match | 
| MCU $\rightarrow$ App | `OK:AUTH` / `ERR:NOT_APPROVED` | Confirms keypad unlock state or rejects unapproved requests | 
| MCU $\rightarrow$ App | `UNLOCKED` / `LOCKED` | Reports servo lock actuation status (5-second auto-relock) | 
| MCU $\rightarrow$ App | `WRONG_PIN` | Sent on an incorrect 4-digit keypad entry | 
| App $\leftrightarrow$ MCU | `<ALARM_KEY>` / `ALARM_ACTIVE` | Triggers or reports hardware alarm state (10 failed voice checks or 3 wrong PINs) | 
| MCU $\rightarrow$ App | `ALARM_RESET` | Sent when the physical Master Reset button (`PB4`) is pressed | 
| App $\rightarrow$ MCU | `BYE` | Cleanly closes the session and returns the lock to idle | 

## Repository Structure

```
Digital-Lock/
├── firmware/
│   ├── main.c                  # Main ATmega32 lock firmware
│   ├── Digital Lock.hex        # Precompiled Intel HEX image (1 MHz internal clock)
│   └── bt-setup/
│       ├── namechange.c        # One-time HC-06 rename utility (Digital_Lock)
│       └── PIN.c               # One-time HC-06 pairing PIN utility
├── android-app/
│   ├── MainActivity.kt         # Kotlin UI, Bluetooth SPP & 82-D voiceprint engine
│   └── AndroidManifest.xml     # Bluetooth, Microphone & TTS permissions
│   └── Digital_lock.apk        # Android APK
├── hardware/
│   ├── digital_lock.pdsprj     # Proteus Design Suite simulation schematic
│   └── schematic.png           # Circuit presentation screenshot
├── extras/
│   ├── atm32_programmer.ino    # Optional DOIT ESP32 DEVKIT V1 Wi-Fi STK500v1 ISP programmer
│   └── ESP_AVRISP/             # Modified ESP_AVRISP library (with BSD license & README)
└── README.md

```

## Setup & Usage

### 1. Configure HC-06 Bluetooth Module (First-Time Setup)

1. Flash `firmware/bt-setup/namechange.c` (and optionally `PIN.c`) to the ATmega32 while the HC-06 is powered on and unpaired (`LED` blinking) to set the broadcast name to `Digital_Lock` at $9600\text{ baud}$.

2. Re-flash the main firmware (`firmware/main.c`).

### 2. Flash the ATmega32 Firmware

Load `firmware/Digital Lock.hex` into Proteus Design Suite for simulation, or flash it directly to the physical ATmega32 via any standard AVR ISP programmer (`avrdude -p m32 -c usbasp -U flash:w:"Digital Lock.hex":i`).

### 3. Install & Run the Android App

1. Build the project in Android Studio (or install the prebuilt `app-debug.apk` from Releases) on an Android device.

2. Pair your phone with **`Digital_Lock`** in Android Bluetooth settings.

3. Open **Digital Lock**, select `Digital_Lock`, and tap **Connect**.

4. Press **`A`** on the hardware keypad to approve the connection, unlock **Voice Enrollment (Admin)** to record 3 voice samples, and tap **Verify My Voice** followed by entering the 4-digit PIN (`1234` + `#`) on the keypad.

## Bonus Utility: Wireless ESP32 AVR ISP Programmer (Optional)

As an extra hardware utility (`extras/atm32_programmer.ino`), a **DOIT ESP32 DEVKIT V1** board can be used as a standalone **STK500v1 TCP-to-SPI programmer** to flash the ATmega32 wirelessly over Wi-Fi when a dedicated USBasp programmer is unavailable.

### ESP32-to-ATmega32 ISP Wiring

| ESP32 Pin | ATmega32 Pin | Level Shifting / Notes | 
| ----- | ----- | ----- | 
| **GPIO 12 (`MISO`)** | `PB6` (`MISO`) | Connected via $1\text{ k}\Omega$ **+** $2\text{ k}\Omega$ **voltage divider** ($5\text{V} \rightarrow 3.3\text{V}$) to protect the ESP32 input pin | 
| **GPIO 13 (`MOSI`)** | `PB5` (`MOSI`) | Direct connection ($3.3\text{V}$ logic HIGH is safely recognized by the $5\text{V}$ ATmega32) | 
| **GPIO 14 (`SCK`)** | `PB7` (`SCK`) | Direct connection ($100\text{ kHz}$ SPI clock) | 
| **GPIO 5 (`RESET`)** | `RESET` (Pin 9) | Drives an NPN transistor base (with pull-up to $+5\text{V}$) to pull ATmega32 `RESET` LOW during programming | 
| **GND** | `GND` | Shared ground reference | 

### Wireless Flashing Steps

1. Copy the modified `extras/ESP_AVRISP/` folder into your Arduino sketchbook `libraries/` directory (`Documents/Arduino/libraries/`).

2. Open `extras/atm32_programmer.ino` in Arduino IDE, select **DOIT ESP32 DEVKIT V1** under **Tools** $\rightarrow$ **Board** (along with your COM port), enter your Wi-Fi credentials, and upload it to the ESP32.

3. Open the Serial Monitor at $115200\text{ baud}$ to read the ESP32's local IP address (TCP port `328`).

4. Flash the compiled `.hex` file over Wi-Fi using `avrdude`:

   ```
   avrdude -c stk500v1 -p m32 -P net:<ESP32_IP>:328 -U flash:w:"Digital Lock.hex":i
   
   ```

> **Library Attribution:** The wireless ISP programmer builds upon the `ESP_AVRISP` TCP-to-SPI implementation by **Kiril Zyapkov** and the original `ArduinoISP` sketch (`version 04m3`, BSD License) by **Randall Bohn**. See `extras/ESP_AVRISP/README.md` for full license details.

## Project Credits

**Supervised By:**

Prof. Mohamed Torad

**Developed By:**

| Name | Student ID | GitHub | 
| ----- | ----- | ----- | 
| Aly Ashraf Aly Abo Ghazala | 20230116 | [@AlyElnegm](https://github.com/AlyElnegm) | 
| Abdelrahman Emad El-Din Mohamed | 20220407 | [@IB00DY](https://github.com/IB00DY) | 

**Institution:** Higher Technological Institute (HTI)

**Department:** Electrical Engineering Department

**Project:** Digital Lock

**Academic Year:** 2026–2027

---

# القفل الرقمي (Digital Lock)

نظام قفل باب ذكي بيومتري ثنائي العامل يجمع بين متحكم **ATmega32** وتطبيق أندرويد مخصص بلغة **Kotlin** (`com.aly.digitallock`). يفرض النظام الموافقة الفيزيائية على الاتصال عبر لوحة المفاتيح، والمصادقة الصوتية المحلية بالبصمة الصوتية **82 بُعداً (MFCC + Pitch)**، ومصافحات أوامر UART مشفرة عبر بلوتوث **HC-06**، بالإضافة إلى نافذة إدخال رقم سري PIN لمدة 30 ثانية عبر لوحة المفاتيح.

![مخطط Digital Lock في Proteus](hardware/schematic.png)

🎥 **شرح كامل للعتاد والمحاكاة والبرمجة:** [مشاهدة على يوتيوب](https://youtu.be/5-6Tlw8L4KU)

## المميزات

- **آلية المصادقة ثنائية العامل:**

1. **الموافقة الفيزيائية على الاتصال:** عند الاتصال عبر البلوتوث يتم إرسال `HELLO` إلى متحكم ATmega32، ويتطلب الأمر ضغطاً فيزيائياً على **`A`** (قبول) أو **`B`** (رفض) من لوحة المفاتيح $4 \times 4$ قبل قبول أي أوامر.

2. **البصمة الصوتية المحلية على الجهاز:** يلتقط $2.5\text{ ثانية}$ من الصوت الأحادي بتردد $16\text{ كيلوهرتز}$، ويستخرج بصمة صوتية مُطبّعة بـ L2 ذات **82 بُعداً** (20 متوسط لمعاملات MFCC، و20 انحرافاً معيارياً، و20 متوسطاً للفروق الزمنية Delta، و20 انحرافاً معيارياً للفروق الزمنية، بالإضافة إلى متوسط طبقة الصوت الأساسية Pitch وانحرافها المعياري)، ثم يقارنها عبر تشابه جيب التمام (Cosine Similarity) بالبصمة الصوتية الرئيسية المسجلة بواسطة المسؤول (الحد الافتراضي: `88%`).

3. **إدخال رمز PIN المؤقت عبر لوحة المفاتيح:** عند تطابق الصوت، يرسل التطبيق `AUTH_KEY` ليفتح لوحة المفاتيح لمدة **30 ثانية** ($3000 \times 10\text{ مللي ثانية}$) لإدخال رمز PIN المكوّن من 4 أرقام متبوعاً بـ `#` (`*` يعمل كمسح للخلف Backspace، و`B` يلغي الجلسة).

- **تسجيل البصمة الصوتية المحمي للمسؤول:** يقيّد تسجيل البصمة الصوتية (متوسط 3 عينات صوتية) وضبط العتبة (`75%–96%`) خلف بيانات اعتماد الجهاز في أندرويد عبر `KeyguardManager` (بصمة الإصبع، أو PIN، أو النمط).

- **الحماية من الاختراق والعبث:** يفعّل إنذاراً سمعياً وبصرياً (`ALARM_ACTIVE` — وميض سريع لـ LED الأحمر مع إنذار الطنان النشط) بعد **3 محاولات خاطئة لرمز PIN** أو **10 محاولات فاشلة للتحقق الصوتي**، ويتطلب ضغطاً فيزيائياً على زر **Master Reset** (`PB4`) على الدائرة لإلغائه.

## مكونات العتاد (Hardware)

- **متحكم ATmega32** (مذبذب RC داخلي بتردد $1\text{ ميجاهرتز}$)

- **وحدة بلوتوث HC-06** (منفذ UART بسرعة $9600\text{ baud}$، مع مقسم جهد $1\text{ كيلوأوم}$ / $2\text{ كيلوأوم}$ على `RXD`)

- **شاشة LCD نصية $16 \times 2$ مع محول PCF8574** عبر $I^2C$ (عنوان `0x27`)

- **لوحة مفاتيح مصفوفية $4 \times 4$**

- **محرك سيرفو صغير SG90** (مشغّل القفل عبر Timer1 Fast PWM بتردد $50\text{ هرتز}$)

- **طنان نشط (Active Buzzer) ومؤشرات LED** (أحمر، أصفر، أخضر مع مقاومات تحديد تيار $330\text{ أوم}$)

- **زر ضغط (Tactile Push Button)** لإعادة الضبط الرئيسية على العتاد (Master Reset)

- **مكثف تنعيم/فصل بسعة $470\text{ }\mu\text{F} - 1000\text{ }\mu\text{F}$**، ولوحة تجارب (Breadboard) وأسلاك توصيل

## التوصيلات وتوزيع الأطراف (Pinout)

| العنصر / الإشارة | طرف ATmega32 | ملاحظات |
| ----- | ----- | ----- |
| **صفوف لوحة المفاتيح (`R1–R4`)** | `PA0 – PA3` | مخارج رقمية (مسح الصفوف نشط منخفض active-LOW) |
| **أعمدة لوحة المفاتيح (`C1–C4`)** | `PA4 – PA7` | مداخل رقمية مع تفعيل مقاومات السحب الداخلية |
| **الطنان النشط (Active Buzzer)** | `PB0` | مخرج رقمي (تغذية صوتية وإنذار) |
| **مؤشر LED الأحمر** | `PB1` | مخرج رقمي (مقاومة $330\text{ }\Omega$) — مقفل / بانتظار / إنذار |
| **مؤشر LED الأصفر** | `PB2` | مخرج رقمي (مقاومة $330\text{ }\Omega$) — يومض عند الطلب؛ ثابت عند تطابق الصوت |
| **مؤشر LED الأخضر** | `PB3` | مخرج رقمي (مقاومة $330\text{ }\Omega$) — الباب مفتوح |
| **زر Master Reset** | `PB4` | مدخل رقمي بمقاومة سحب داخلية (نشط منخفض إلى `GND`) |
| **شاشة $I^2C$ LCD (`SCL` / `SDA`)** | `PC0` / `PC1` | ناقل TWI العتادي إلى `PCF8574` (`0x27`) |
| **HC-06 `TXD`** $\rightarrow$ **MCU `RXD`** | `PD0` | استقبال UART بسرعة $9600\text{ baud}$ |
| **MCU `TXD`** $\rightarrow$ **HC-06 `RXD`** | `PD1` | إرسال UART بسرعة $9600\text{ baud}$ عبر **مقسم جهد $1\text{ k}\Omega$ + $2\text{ k}\Omega$** ($5\text{V} \rightarrow 3.3\text{V}$) |
| **إشارة PWM لمحرك السيرفو** | `PD5` (`OC1A`) | Timer1 Fast PWM ($50\text{ Hz}$، نبضة $1.0\text{ ms}$ للقفل / $2.0\text{ ms}$ للفتح) |

> **ملاحظة هاردوير:** ضع مكثفاً إلكتروليتياً بسعة $470\text{ }\mu\text{F} - 1000\text{ }\mu\text{F}$ بين $+5\text{V}$ و`GND` بالقرب من محرك السيرفو (أو غذّ السيرفو من مصدر $5\text{V}$ مستقل مشترك في `GND`) لتجنب هبوط الجهد أثناء الحركة.

## بروتوكول الاتصال التسلسلي UART

يعمل الاتصال بسرعة $9600\text{ baud}$ **(8N1)** عبر Bluetooth SPP (`00001101-0000-1000-8000-00805F9B34FB`):

| الاتجاه | الرسالة | الوصف |
| ----- | ----- | ----- |
| التطبيق $\rightarrow$ المتحكم | `HELLO` | يطلب الموافقة على الجلسة من لوحة المفاتيح على العتاد |
| المتحكم $\rightarrow$ التطبيق | `CONN_OK` / `CONN_DENIED` | تُرسل عند ضغط المستخدم على `A` (قبول) أو `B` (رفض) |
| التطبيق $\rightarrow$ المتحكم | `<AUTH_KEY>` | يفتح لوحة المفاتيح لمدة 30 ثانية بعد تطابق البصمة الصوتية |
| المتحكم $\rightarrow$ التطبيق | `OK:AUTH` / `ERR:NOT_APPROVED` | يؤكد حالة فتح لوحة المفاتيح أو يرفض الطلبات غير المعتمدة |
| المتحكم $\rightarrow$ التطبيق | `UNLOCKED` / `LOCKED` | يبلّغ بحالة قفل/فتح السيرفو (إعادة قفل تلقائية بعد 5 ثوانٍ) |
| المتحكم $\rightarrow$ التطبيق | `WRONG_PIN` | تُرسل عند إدخال رمز PIN مكون من 4 أرقام بشكل خاطئ |
| التطبيق $\leftrightarrow$ المتحكم | `<ALARM_KEY>` / `ALARM_ACTIVE` | يفعّل أو يبلّغ بحالة الإنذار على العتاد (10 محاولات صوتية فاشلة أو 3 أرقام PIN خاطئة) |
| المتحكم $\rightarrow$ التطبيق | `ALARM_RESET` | تُرسل عند الضغط الفيزيائي على زر Master Reset (`PB4`) |
| التطبيق $\rightarrow$ المتحكم | `BYE` | يغلق الجلسة بشكل نظيف ويعيد القفل إلى وضع الخمول |

## هيكل المستودع (Repository Structure)

```text
Digital-Lock/
├── firmware/
│   ├── main.c                  # برمجية القفل الرئيسية لمتحكم ATmega32
│   ├── Digital Lock.hex        # ملف HEX المترجم مسبقاً (ساعة داخلية 1 MHz)
│   └── bt-setup/
│       ├── namechange.c        # أداة تهيئة لمرة واحدة لتغيير اسم HC-06 إلى Digital_Lock
│       └── PIN.c               # أداة تهيئة لمرة واحدة لتغيير رمز اقتران HC-06
├── android-app/
│   ├── MainActivity.kt         # واجهة Kotlin واتصال Bluetooth SPP ومحرك البصمة الصوتية 82-D
│   └── AndroidManifest.xml     # صلاحيات البلوتوث والميكروفون وTTS
│   └── Digital_lock.apk        # ملف تثبيت أندرويد APK
├── hardware/
│   ├── digital_lock.pdsprj     # مخطط المحاكاة في Proteus Design Suite
│   └── schematic.png           # لقطة عرض مخطط الدائرة
├── extras/
│   ├── atm32_programmer.ino    # مبرمج ISP لاسلكي اختياري عبر Wi-Fi (STK500v1) باستخدام DOIT ESP32 DEVKIT V1
│   └── ESP_AVRISP/             # مكتبة ESP_AVRISP المعدّلة (مع رخصة BSD الأصلية وملف README)
└── README.md
```

## الإعداد والاستخدام

### 1. تهيئة وحدة بلوتوث HC-06 (الإعداد الأولي)

1. ارفع `firmware/bt-setup/namechange.c` (و`PIN.c` اختيارياً) إلى متحكم ATmega32 بينما وحدة HC-06 مزوّدة بالطاقة وغير مقترنة (`LED` يومض) لضبط اسم البث على `Digital_Lock` بسرعة $9600\text{ baud}$.

2. أعد رفع البرمجية الرئيسية (`firmware/main.c`).

### 2. برمجة متحكم ATmega32

حمّل ملف `firmware/Digital Lock.hex` داخل Proteus Design Suite للمحاكاة، أو ارفعه مباشرة إلى متحكم ATmega32 الفعلي عبر أي مبرمج AVR ISP قياسي (`avrdude -p m32 -c usbasp -U flash:w:"Digital Lock.hex":i`).

### 3. تثبيت وتشغيل تطبيق أندرويد

1. ابنِ المشروع في Android Studio (أو ثبّت ملف `app-debug.apk` الجاهز من قسم Releases) على هاتف أندرويد.

2. قم بإقران هاتفك مع **`Digital_Lock`** من إعدادات البلوتوث في أندرويد.

3. افتح تطبيق **Digital Lock**، واختر `Digital_Lock`، ثم اضغط **Connect**.

4. اضغط **`A`** على لوحة المفاتيح الفيزيائية للموافقة على الاتصال، وافتح **Voice Enrollment (Admin)** لتسجيل 3 عينات صوتية، ثم اضغط **Verify My Voice** وأدخل رمز PIN المكون من 4 أرقام (`1234` + `#`) على لوحة المفاتيح.

## أداة إضافية: مبرمج AVR ISP لاسلكي عبر ESP32 (اختياري)

كأداة عتاد إضافية (`extras/atm32_programmer.ino`)، يمكن استخدام لوحة **DOIT ESP32 DEVKIT V1** كجسر **STK500v1 TCP-to-SPI** لاسلكي لبرمجة ATmega32 عبر Wi-Fi عند عدم توفر مبرمج USBasp مستقل.

### توصيلات ISP بين ESP32 وATmega32

| طرف ESP32 | طرف ATmega32 | تحويل المستويات / ملاحظات |
| ----- | ----- | ----- |
| **GPIO 12 (`MISO`)** | `PB6` (`MISO`) | موصّل عبر **مقسم جهد $1\text{ k}\Omega$ + $2\text{ k}\Omega$** ($5\text{V} \rightarrow 3.3\text{V}$) لحماية دخل ESP32 |
| **GPIO 13 (`MOSI`)** | `PB5` (`MOSI`) | توصيل مباشر (منطق $3.3\text{V}$ المرتفع يُقرأ كـ HIGH بأمان بواسطة ATmega32 ذي الجهد $5\text{V}$) |
| **GPIO 14 (`SCK`)** | `PB7` (`SCK`) | توصيل مباشر (تردد ساعة SPI بمقدار $100\text{ kHz}$) |
| **GPIO 5 (`RESET`)** | `RESET` (طرف 9) | يغذّي قاعدة ترانزستور NPN (مع مقاومة سحب للأعلى إلى $+5\text{V}$) لسحب `RESET` في ATmega32 إلى LOW أثناء البرمجة |
| **GND** | `GND` | أرضي مشترك |

### خطوات البرمجة اللاسلكية

1. انسخ مجلد `extras/ESP_AVRISP/` المعدّل إلى مجلد مكتبات Arduino (`Documents/Arduino/libraries/`).

2. افتح `extras/atm32_programmer.ino` في Arduino IDE، واختر **DOIT ESP32 DEVKIT V1** من **Tools** $\rightarrow$ **Board** (مع منفذ COM المناسب)، وأدخل بيانات شبكة Wi-Fi الخاصة بك، ثم ارفعه إلى ESP32.

3. افتح Serial Monitor بسرعة $115200\text{ baud}$ لمعرفة عنوان IP المحلي للوحة ESP32 (منفذ TCP رقم `328`).

4. ارفع ملف `.hex` المترجم عبر Wi-Fi باستخدام `avrdude`:

   ```bash
   avrdude -c stk500v1 -p m32 -P net:<ESP32_IP>:328 -U flash:w:"Digital Lock.hex":i
   ```

> **إسناد المكتبة:** يعتمد مبرمج ISP اللاسلكي على تنفيذ `ESP_AVRISP` لتحويل TCP إلى SPI بواسطة **Kiril Zyapkov** وعلى برنامج `ArduinoISP` الأصلي (`version 04m3`، رخصة BSD) بواسطة **Randall Bohn**. راجع `extras/ESP_AVRISP/README.md` للاطلاع على تفاصيل الرخصة الكاملة.

## فريق العمل والمعلومات الأكاديمية

**إشراف:**

أ.د. محمد طراد (Prof. Mohamed Torad)

**تنفيذ:**

| الاسم | الرقم الجامعي | GitHub |
| ----- | ----- | ----- |
| علي أشرف علي أبو غزالة | 20230116 | [@AlyElnegm](https://github.com/AlyElnegm) |
| عبد الرحمن عماد الدين محمد | 20220407 | [@IB00DY](https://github.com/IB00DY) |

**المؤسسة التعليمية:** المعهد التكنولوجي العالي (HTI)

**القسم:** قسم الهندسة الكهربائية

**المشروع:** Digital Lock

**العام الأكاديمي:** 2026–2027
