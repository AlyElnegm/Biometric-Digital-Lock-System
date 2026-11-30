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
