#include <WiFi.h>
#include <SPI.h>

const char* ssid = "WE_1BD9A8";
const char* pass = "c28d87f6";
const uint16_t TCP_PORT = 328;

#define PIN_MISO  12
#define PIN_MOSI  13
#define PIN_SCK   14
#define PIN_RESET 5

WiFiServer server(TCP_PORT);
WiFiClient client;

bool pmode = false;
uint16_t here = 0;
uint8_t buff[256];

uint8_t getch() {
  unsigned long start = millis();
  while (!client.available()) {
    if (!client.connected() || (millis() - start > 2000)) {
      return 0;
    }
    delay(1);
  }
  return client.read();
}

void fill(int n) {
  for (int i = 0; i < n; i++) {
    buff[i] = getch();
  }
}

void empty_reply() {
  if (getch() == 0x20) {
    uint8_t resp[2] = {0x14, 0x10};
    client.write(resp, 2);
    client.flush();
  } else {
    client.write((uint8_t)0x15);
    client.flush();
  }
}

void breply(uint8_t b) {
  if (getch() == 0x20) {
    uint8_t resp[3] = {0x14, b, 0x10};
    client.write(resp, 3);
    client.flush();
  } else {
    client.write((uint8_t)0x15);
    client.flush();
  }
}

uint8_t spi_transaction(uint8_t a, uint8_t b, uint8_t c, uint8_t d) {
  SPI.transfer(a);
  SPI.transfer(b);
  SPI.transfer(c);
  return SPI.transfer(d);
}

void start_pmode() {
  pinMode(PIN_MISO, INPUT);
  pinMode(PIN_MOSI, OUTPUT);
  pinMode(PIN_SCK, OUTPUT);
  digitalWrite(PIN_SCK, LOW);
  digitalWrite(PIN_MOSI, LOW);

  // GPIO5 HIGH turns NPN transistor ON -> pulls ATmega32 RESET LOW
  digitalWrite(PIN_RESET, HIGH);
  delay(25);
  digitalWrite(PIN_RESET, LOW);
  delay(10);
  digitalWrite(PIN_RESET, HIGH);
  delay(25);

  SPI.begin(PIN_SCK, PIN_MISO, PIN_MOSI, -1);
  SPI.beginTransaction(SPISettings(100000, MSBFIRST, SPI_MODE0));

  SPI.transfer(0xAC);
  SPI.transfer(0x53);
  uint8_t echo = SPI.transfer(0x00);
  SPI.transfer(0x00);
  Serial.printf("[ISP] ProgEnable echo: 0x%02X (expected 0x53)\n", echo);
  pmode = true;
}

void end_pmode() {
  if (pmode) {
    SPI.endTransaction();
    SPI.end();
  }
  pinMode(PIN_MOSI, INPUT);
  pinMode(PIN_SCK, INPUT);
  // GPIO5 LOW turns NPN transistor OFF -> ATmega32 RESET pulled HIGH
  digitalWrite(PIN_RESET, LOW);
  pmode = false;
}

void handle_stk500() {
  uint8_t ch = getch();
  switch (ch) {
    case 0x30: // STK_GET_SYNC
      empty_reply();
      break;

    case 0x31: // STK_GET_SIGN_ON
      if (getch() == 0x20) {
        uint8_t msg[] = {0x14, 'A', 'V', 'R', ' ', 'I', 'S', 'P', 0x10};
        client.write(msg, sizeof(msg));
        client.flush();
      } else {
        client.write((uint8_t)0x15);
        client.flush();
      }
      break;

    case 0x41: { // STK_GET_PARAMETER
      uint8_t param = getch();
      if (param == 0x80) breply(0x02);
      else if (param == 0x81) breply(0x01);
      else if (param == 0x82) breply(0x12);
      else if (param == 0x98) breply(0x03);
      else breply(0x00);
      break;
    }

    case 0x42: // STK_SET_DEVICE
      fill(20);
      empty_reply();
      break;

    case 0x45: { // STK_SET_DEVICE_EXT
      uint8_t len = getch();
      if (len > 1) fill(len - 1);
      empty_reply();
      break;
    }

    case 0x50: // STK_ENTER_PROGMODE
      if (!pmode) start_pmode();
      empty_reply();
      break;

    case 0x51: // STK_LEAVE_PROGMODE
      end_pmode();
      empty_reply();
      break;

    case 0x55: { // STK_LOAD_ADDRESS
      uint8_t lo = getch();
      uint8_t hi = getch();
      here = lo | (hi << 8);
      empty_reply();
      break;
    }

    case 0x56: { // STK_UNIVERSAL
      fill(4);
      uint8_t res = spi_transaction(buff[0], buff[1], buff[2], buff[3]);
      breply(res);
      break;
    }

    case 0x64: { // STK_PROG_PAGE
      uint16_t length = (getch() << 8) | getch();
      uint8_t memtype = getch();
      if (length > sizeof(buff)) length = sizeof(buff);
      fill(length);
      if (getch() != 0x20) {
        client.write((uint8_t)0x15);
        client.flush();
        break;
      }
      if (memtype == 'F') {
        uint16_t page_addr = here;
        for (uint16_t i = 0; i < length; i += 2) {
          spi_transaction(0x40, (here >> 8) & 0xFF, here & 0xFF, buff[i]);
          spi_transaction(0x48, (here >> 8) & 0xFF, here & 0xFF, buff[i + 1]);
          here++;
        }
        spi_transaction(0x4C, (page_addr >> 8) & 0xFF, page_addr & 0xFF, 0x00);
        delay(10);
      } else if (memtype == 'E') {
        uint16_t eaddr = here * 2;
        for (uint16_t i = 0; i < length; i++) {
          spi_transaction(0xC0, ((eaddr + i) >> 8) & 0xFF, (eaddr + i) & 0xFF, buff[i]);
          delay(10);
        }
      }
      uint8_t resp[2] = {0x14, 0x10};
      client.write(resp, 2);
      client.flush();
      break;
    }

    case 0x74: { // STK_READ_PAGE
      uint16_t length = (getch() << 8) | getch();
      uint8_t memtype = getch();
      if (getch() != 0x20) {
        client.write((uint8_t)0x15);
        client.flush();
        break;
      }
      client.write((uint8_t)0x14);
      if (memtype == 'F') {
        for (uint16_t i = 0; i < length; i += 2) {
          uint8_t lo = spi_transaction(0x20, (here >> 8) & 0xFF, here & 0xFF, 0x00);
          uint8_t hi = spi_transaction(0x28, (here >> 8) & 0xFF, here & 0xFF, 0x00);
          here++;
          client.write(lo);
          client.write(hi);
        }
      } else if (memtype == 'E') {
        uint16_t eaddr = here * 2;
        for (uint16_t i = 0; i < length; i++) {
          uint8_t val = spi_transaction(0xA0, ((eaddr + i) >> 8) & 0xFF, (eaddr + i) & 0xFF, 0x00);
          client.write(val);
        }
      }
      client.write((uint8_t)0x10);
      client.flush();
      break;
    }

    case 0x75: { // STK_READ_SIGN
      if (getch() == 0x20) {
        uint8_t s0 = spi_transaction(0x30, 0x00, 0x00, 0x00);
        uint8_t s1 = spi_transaction(0x30, 0x00, 0x01, 0x00);
        uint8_t s2 = spi_transaction(0x30, 0x00, 0x02, 0x00);
        uint8_t resp[5] = {0x14, s0, s1, s2, 0x10};
        client.write(resp, 5);
        client.flush();
      } else {
        client.write((uint8_t)0x15);
        client.flush();
      }
      break;
    }

    default:
      if (ch != 0) empty_reply();
      break;
  }
}

void setup() {
  pinMode(PIN_RESET, OUTPUT);
  digitalWrite(PIN_RESET, LOW); // Keep ATmega32 RESET HIGH at boot

  Serial.begin(115200);
  WiFi.begin(ssid, pass);
  while (WiFi.status() != WL_CONNECTED) {
    delay(250);
  }
  Serial.print("IP: ");
  Serial.println(WiFi.localIP());
  server.begin();
}

void loop() {
  client = server.available();
  if (!client) return;

  client.setNoDelay(true);
  Serial.println("[TCP] Client connected");

  unsigned long last_activity = millis();
  while (client.connected() && (millis() - last_activity < 60000)) {
    if (client.available()) {
      last_activity = millis();
      handle_stk500();
    }
    delay(1);
  }

  end_pmode();
  client.stop();
  Serial.println("[TCP] Client closed");
}