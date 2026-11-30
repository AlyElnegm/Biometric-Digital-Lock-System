#define F_CPU 1000000UL

#include <avr/io.h>
#include <avr/interrupt.h>
#include <util/delay.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

/* ================= CONFIGURATION ================= */

#define LCD_ADDR            0x27
#define LCD_BACKLIGHT       0x08
#define LCD_EN              0x04
#define LCD_RS              0x01

#define PASSWORD_LENGTH     4
#define MAX_KEYPAD_TRIALS   3
#define AUTH_TIMEOUT        3000   // 3000 x 10ms = 30 seconds

#define AUTH_KEY            "V9#kP2!mX8@qL5%zR7&wT4*N"
#define ALARM_KEY           "L4@nB7!pQ1#vM6&xZ3*K8%H"

const char correct_password[PASSWORD_LENGTH + 1] = "1234";

/* ================= PORTB: BUZZER, LEDS & MASTER RESET ================= */

#define BUZZER_PIN          PB0
#define LED_RED_PIN         PB1
#define LED_YELLOW_PIN      PB2
#define LED_GREEN_PIN       PB3
#define MASTER_RST_PIN      PB4

void io_v2_init(void)
{
	// PB0..PB3 outputs (Buzzer + 3 LEDs), PB4 input (Master Reset)
	DDRB |= (1 << BUZZER_PIN) | (1 << LED_RED_PIN) | (1 << LED_YELLOW_PIN) | (1 << LED_GREEN_PIN);
	DDRB &= ~(1 << MASTER_RST_PIN);

	// Enable internal pull-up on PB4, start with Red LED ON
	PORTB = (1 << MASTER_RST_PIN) | (1 << LED_RED_PIN);
}

void set_leds(uint8_t red, uint8_t yellow, uint8_t green)
{
	if (red)    PORTB |=  (1 << LED_RED_PIN);
	else        PORTB &= ~(1 << LED_RED_PIN);

	if (yellow) PORTB |=  (1 << LED_YELLOW_PIN);
	else        PORTB &= ~(1 << LED_YELLOW_PIN);

	if (green)  PORTB |=  (1 << LED_GREEN_PIN);
	else        PORTB &= ~(1 << LED_GREEN_PIN);
}

void buzzer_on(void)
{
	PORTB |= (1 << BUZZER_PIN);
}

void buzzer_off(void)
{
	PORTB &= ~(1 << BUZZER_PIN);
}

void beep_ms(uint16_t duration_ms)
{
	buzzer_on();
	while (duration_ms--)
	_delay_ms(1);
	buzzer_off();
}

void sound_keypress(void)
{
	beep_ms(30);
}

void sound_double_chirp(void)
{
	beep_ms(60);
	_delay_ms(60);
	beep_ms(60);
}

void sound_error(void)
{
	beep_ms(180);
	_delay_ms(80);
	beep_ms(250);
}

void sound_unlock(void)
{
	beep_ms(70);
	_delay_ms(40);
	beep_ms(70);
	_delay_ms(40);
	beep_ms(160);
}

uint8_t master_reset_pressed(void)
{
	if (!(PINB & (1 << MASTER_RST_PIN)))
	{
		_delay_ms(25);
		if (!(PINB & (1 << MASTER_RST_PIN)))
		{
			while (!(PINB & (1 << MASTER_RST_PIN)))
			_delay_ms(5);
			return 1;
		}
	}
	return 0;
}

/* ================= LCD DRIVER ================= */

static void twi_init(void)
{
	TWSR = 0x00;
	TWBR = 2;
	TWCR = (1 << TWEN);
}

static void twi_start(void)
{
	TWCR = (1 << TWINT) | (1 << TWSTA) | (1 << TWEN);
	while (!(TWCR & (1 << TWINT)));
}

static void twi_stop(void)
{
	TWCR = (1 << TWINT) | (1 << TWSTO) | (1 << TWEN);
	_delay_us(50);
}

static void twi_write(uint8_t data)
{
	TWDR = data;
	TWCR = (1 << TWINT) | (1 << TWEN);
	while (!(TWCR & (1 << TWINT)));
}

static void pcf8574_write(uint8_t data)
{
	twi_start();
	twi_write(LCD_ADDR << 1);
	twi_write(data | LCD_BACKLIGHT);
	twi_stop();
}

static void lcd_pulse_enable(uint8_t data)
{
	pcf8574_write(data | LCD_EN);
	_delay_us(1);
	pcf8574_write(data & ~LCD_EN);
	_delay_us(50);
}

static void lcd_write_4bits(uint8_t nibble_with_ctrl)
{
	pcf8574_write(nibble_with_ctrl);
	lcd_pulse_enable(nibble_with_ctrl);
}

static void lcd_send(uint8_t value, uint8_t mode)
{
	uint8_t high_nibble = (value & 0xF0) | mode;
	uint8_t low_nibble  = ((value << 4) & 0xF0) | mode;

	lcd_write_4bits(high_nibble);
	lcd_write_4bits(low_nibble);
}

void lcd_cmd(uint8_t cmd)
{
	lcd_send(cmd, 0x00);
	if (cmd == 0x01 || cmd == 0x02)
	_delay_ms(2);
}

void lcd_char(char c)
{
	lcd_send((uint8_t)c, LCD_RS);
}

void lcd_print(const char *str)
{
	while (*str)
	lcd_char(*str++);
}

void lcd_set_cursor(uint8_t row, uint8_t col)
{
	uint8_t addr = (row == 0) ? (0x80 + col) : (0xC0 + col);
	lcd_cmd(addr);
}

// Flicker-free 16-char line writer
void lcd_print_line(uint8_t row, const char *str)
{
	lcd_set_cursor(row, 0);
	uint8_t i = 0;
	while (str[i] && i < 16)
	{
		lcd_char(str[i++]);
	}
	while (i < 16)
	{
		lcd_char(' ');
		i++;
	}
}

void lcd_clear(void)
{
	lcd_cmd(0x01);
}

void lcd_init(void)
{
	twi_init();
	_delay_ms(50);

	lcd_write_4bits(0x30);
	_delay_ms(5);
	lcd_write_4bits(0x30);
	_delay_us(150);
	lcd_write_4bits(0x30);
	_delay_us(150);
	lcd_write_4bits(0x20);
	_delay_us(150);

	lcd_cmd(0x28);
	lcd_cmd(0x0C);
	lcd_cmd(0x06);
	lcd_cmd(0x01);
}

/* ================= KEYPAD DRIVER ================= */

const char keypad[4][4] = {
	{'1','2','3','A'},
	{'4','5','6','B'},
	{'7','8','9','C'},
	{'*','0','#','D'}
};

void keypad_init(void)
{
	DDRA = 0x0F;
	PORTA = 0xFF;
}

char keypad_raw(void)
{
	for (uint8_t row = 0; row < 4; row++)
	{
		PORTA = 0xFF;
		PORTA &= ~(1 << row);
		_delay_us(5);

		uint8_t columns = (PINA >> 4) & 0x0F;
		for (uint8_t col = 0; col < 4; col++)
		{
			if (!(columns & (1 << col)))
			return keypad[row][col];
		}
	}
	return 0;
}

char keypad_getkey(void)
{
	char key = keypad_raw();
	if (key)
	{
		_delay_ms(20);
		if (keypad_raw() == key)
		{
			while (keypad_raw() != 0)
			_delay_ms(5);
			return key;
		}
	}
	return 0;
}

/* ================= SERVO CONTROL ================= */

void servo_init(void)
{
	DDRD |= (1 << PD5);
	// Timer1 Fast PWM, mode 14, TOP = ICR1 (50 Hz at 1 MHz)
	TCCR1A = (1 << COM1A1) | (1 << WGM11);
	TCCR1B = (1 << WGM13) | (1 << WGM12) | (1 << CS11);
	ICR1 = 2499;
	OCR1A = 125; // Lock position
}

void servo_lock(void)
{
	OCR1A = 125;
}

void servo_unlock(void)
{
	OCR1A = 250;
}

/* ================= BLUETOOTH UART ================= */

#define RX_BUF_SIZE 64
volatile char rx_ring[RX_BUF_SIZE];
volatile uint8_t rx_head = 0;
volatile uint8_t rx_tail = 0;

ISR(USART_RXC_vect)
{
	char data = UDR;
	uint8_t next = (rx_head + 1) % RX_BUF_SIZE;
	if (next != rx_tail)
	{
		rx_ring[rx_head] = data;
		rx_head = next;
	}
}

void uart_init(void)
{
	UCSRA = (1 << U2X);
	UBRRH = 0;
	UBRRL = 12; // 9600 baud @ 1 MHz
	UCSRB = (1 << RXEN) | (1 << TXEN) | (1 << RXCIE);
	UCSRC = (1 << URSEL) | (1 << UCSZ1) | (1 << UCSZ0);
	sei();
}

void uart_write_char(char c)
{
	while (!(UCSRA & (1 << UDRE)));
	UDR = c;
}

void uart_print(const char *str)
{
	while (*str)
	uart_write_char(*str++);
}

uint8_t uart_available(void)
{
	return (rx_head != rx_tail);
}

char uart_read(void)
{
	while (!uart_available());
	char data = rx_ring[rx_tail];
	rx_tail = (rx_tail + 1) % RX_BUF_SIZE;
	return data;
}

/* ================= SYSTEM STATE MACHINE ================= */

typedef enum {
	STATE_WAIT_CONNECT = 0,
	STATE_WAIT_APPROVAL,
	STATE_WAIT_VOICE,
	STATE_KEYPAD_AUTH,
	STATE_ALARM
} SystemState;

SystemState sys_state = STATE_WAIT_CONNECT;
uint8_t screen_dirty = 1;
uint8_t keypad_wrong_trials = 0;
uint16_t auth_timer = 0;

char bluetooth_buffer[64];
uint8_t bluetooth_index = 0;

char entered_password[PASSWORD_LENGTH + 1];
uint8_t password_index = 0;

void reset_password(void)
{
	password_index = 0;
	memset(entered_password, 0, sizeof(entered_password));
}

void trigger_alarm(void)
{
	sys_state = STATE_ALARM;
	screen_dirty = 1;
	auth_timer = 0;
	reset_password();
	servo_lock();
	set_leds(1, 0, 0);
	uart_print("ALARM_ACTIVE\r\n");
}

void perform_master_reset(void)
{
	buzzer_off();
	servo_lock();
	keypad_wrong_trials = 0;
	auth_timer = 0;
	bluetooth_index = 0;
	reset_password();
	set_leds(1, 0, 0);

	lcd_print_line(0, "SYSTEM RESET");
	lcd_print_line(1, "All States Clear");
	sound_double_chirp();
	uart_print("ALARM_RESET\r\n");
	_delay_ms(1000);

	sys_state = STATE_WAIT_CONNECT;
	screen_dirty = 1;
}

// Interruptible delay so Master Reset works instantly even during unlock/messages
uint8_t delay_with_reset_check(uint16_t ms)
{
	uint16_t steps = ms / 10;
	for (uint16_t i = 0; i < steps; i++)
	{
		if (master_reset_pressed())
		{
			perform_master_reset();
			return 1;
		}
		_delay_ms(10);
	}
	return 0;
}

void bluetooth_poll(void)
{
	while (uart_available())
	{
		char received = uart_read();

		if (received == '\r' || received == '\n')
		{
			if (bluetooth_index == 0)
			continue;

			bluetooth_buffer[bluetooth_index] = '\0';

			// Alarm trigger works in any non-alarm state (e.g., 10 failed voice checks)
			if (strcmp(bluetooth_buffer, ALARM_KEY) == 0)
			{
				uart_print("OK:ALARM\r\n");
				trigger_alarm();
			}
			else if (sys_state == STATE_ALARM)
			{
				uart_print("ERR:ALARM_LOCKED\r\n");
			}
			else if (strcmp(bluetooth_buffer, "HELLO") == 0)
			{
				if (sys_state == STATE_WAIT_CONNECT)
				{
					sys_state = STATE_WAIT_APPROVAL;
					screen_dirty = 1;
					sound_double_chirp();
				}
				else if (sys_state == STATE_WAIT_VOICE || sys_state == STATE_KEYPAD_AUTH)
				{
					uart_print("CONN_OK\r\n");
				}
			}
			else if (strcmp(bluetooth_buffer, "BYE") == 0)
			{
				auth_timer = 0;
				reset_password();
				sys_state = STATE_WAIT_CONNECT;
				screen_dirty = 1;
			}
			else if (strcmp(bluetooth_buffer, AUTH_KEY) == 0)
			{
				if (sys_state == STATE_WAIT_VOICE || sys_state == STATE_KEYPAD_AUTH)
				{
					sys_state = STATE_KEYPAD_AUTH;
					auth_timer = 0;
					screen_dirty = 1;
					uart_print("OK:AUTH\r\n");
				}
				else
				{
					uart_print("ERR:NOT_APPROVED\r\n");
					sound_error();
				}
			}
			else
			{
				uart_print("ERR:INVALID_CMD\r\n");
			}

			bluetooth_index = 0;
		}
		else
		{
			if (bluetooth_index < sizeof(bluetooth_buffer) - 1)
			bluetooth_buffer[bluetooth_index++] = received;
			else
			bluetooth_index = 0;
		}
	}
}

/* ================= KEYPAD & PASSWORD UI ================= */

void show_password_screen(void)
{
	char header[17];
	uint8_t tries_left = MAX_KEYPAD_TRIALS - keypad_wrong_trials;
	snprintf(header, sizeof(header), "PIN (%u %s):", tries_left, (tries_left == 1) ? "try" : "tries");
	lcd_print_line(0, header);
	lcd_print_line(1, "");
}

void update_password_display(void)
{
	char line[17];
	for (uint8_t i = 0; i < password_index && i < 16; i++)
	line[i] = '*';
	line[password_index] = '\0';
	lcd_print_line(1, line);
}

void unlock_sequence(void)
{
	keypad_wrong_trials = 0;
	set_leds(0, 0, 1); // Green LED ON
	lcd_print_line(0, "Access Granted");
	lcd_print_line(1, "Door Unlocked");

	uart_print("UNLOCKED\r\n");
	sound_unlock();
	servo_unlock();

	if (delay_with_reset_check(5000))
	return;

	servo_lock();
	uart_print("LOCKED\r\n");

	reset_password();
	auth_timer = 0;
	sys_state = STATE_WAIT_VOICE;
	screen_dirty = 1;
}

void check_password(void)
{
	entered_password[password_index] = '\0';

	if (strcmp(entered_password, correct_password) == 0)
	{
		unlock_sequence();
	}
	else
	{
		keypad_wrong_trials++;
		sound_error();

		if (keypad_wrong_trials >= MAX_KEYPAD_TRIALS)
		{
			trigger_alarm();
			return;
		}

		uint8_t tries_left = MAX_KEYPAD_TRIALS - keypad_wrong_trials;
		char msg[17];
		snprintf(msg, sizeof(msg), "Tries left: %u", tries_left);

		lcd_print_line(0, "Wrong Password!");
		lcd_print_line(1, msg);
		uart_print("WRONG_PIN\r\n");

		if (delay_with_reset_check(1200))
		return;

		reset_password();
		show_password_screen();
	}
}

/* ================= MAIN PROGRAM ================= */

int main(void)
{
	io_v2_init();
	lcd_init();
	keypad_init();
	uart_init();
	servo_init();

	reset_password();
	uint8_t blink_counter = 0;
	uint8_t blink_state = 0;

	while (1)
	{
		if (master_reset_pressed())
		{
			perform_master_reset();
			continue;
		}

		bluetooth_poll();
		char key = keypad_getkey();
		if (key)
		sound_keypress();

		switch (sys_state)
		{
			case STATE_WAIT_CONNECT:
			set_leds(1, 0, 0); // Red ON
			if (screen_dirty)
			{
				lcd_print_line(0, "Connect via BT");
				lcd_print_line(1, "Waiting for App");
				screen_dirty = 0;
			}
			break;

			case STATE_WAIT_APPROVAL:
			if (screen_dirty)
			{
				lcd_print_line(0, "App Connecting..");
				lcd_print_line(1, "A:Accept  B:Deny");
				screen_dirty = 0;
			}

			// Blink Yellow LED while awaiting user decision
			if (++blink_counter >= 30)
			{
				blink_counter = 0;
				blink_state = !blink_state;
				set_leds(1, blink_state, 0);
			}

			if (key == 'A')
			{
				sound_unlock();
				uart_print("CONN_OK\r\n");
				sys_state = STATE_WAIT_VOICE;
				screen_dirty = 1;
			}
			else if (key == 'B')
			{
				sound_error();
				uart_print("CONN_DENIED\r\n");
				lcd_print_line(0, "Connection");
				lcd_print_line(1, "Refused!");
				if (!delay_with_reset_check(1000))
				{
					sys_state = STATE_WAIT_CONNECT;
					screen_dirty = 1;
				}
			}
			break;

			case STATE_WAIT_VOICE:
			set_leds(1, 0, 0); // Red ON until voice verified
			if (screen_dirty)
			{
				lcd_print_line(0, "App Connected!");
				lcd_print_line(1, "Waiting Voice...");
				screen_dirty = 0;
			}

			// Allow revoking connection anytime with 'B'
			if (key == 'B')
			{
				sound_error();
				uart_print("CONN_DENIED\r\n");
				sys_state = STATE_WAIT_CONNECT;
				screen_dirty = 1;
			}
			break;

			case STATE_KEYPAD_AUTH:
			set_leds(0, 1, 0); // Yellow ON (Voice Verified)

			if (auth_timer == 0)
			{
				lcd_print_line(0, "Voice Verified!");
				lcd_print_line(1, "Keypad Unlocked");
				sound_double_chirp();
				if (delay_with_reset_check(1000))
				break;

				reset_password();
				show_password_screen();
				auth_timer = 1;
				break;
			}

			if (auth_timer >= AUTH_TIMEOUT)
			{
				auth_timer = 0;
				reset_password();
				sound_error();
				lcd_print_line(0, "Session Expired");
				lcd_print_line(1, "Verify Voice");
				if (!delay_with_reset_check(1200))
				{
					sys_state = STATE_WAIT_VOICE;
					screen_dirty = 1;
				}
				break;
			}

			if (key >= '0' && key <= '9')
			{
				if (password_index < PASSWORD_LENGTH)
				{
					entered_password[password_index++] = key;
					update_password_display();
				}
			}
			else if (key == '*')
			{
				if (password_index > 0)
				{
					password_index--;
					entered_password[password_index] = '\0';
					update_password_display();
				}
			}
			else if (key == '#')
			{
				if (password_index == PASSWORD_LENGTH)
				{
					check_password();
				}
			}
			else if (key == 'B')
			{
				sound_error();
				auth_timer = 0;
				reset_password();
				uart_print("CONN_DENIED\r\n");
				sys_state = STATE_WAIT_CONNECT;
				screen_dirty = 1;
			}

			if (sys_state == STATE_KEYPAD_AUTH)
			auth_timer++;
			break;

			case STATE_ALARM:
			if (screen_dirty)
			{
				lcd_print_line(0, "ALARM! LOCKED");
				lcd_print_line(1, "Press Master RST");
				screen_dirty = 0;
			}

			// Rapidly strobe Red LED + pulse active buzzer siren
			if (++blink_counter >= 15)
			{
				blink_counter = 0;
				blink_state = !blink_state;
				set_leds(blink_state, 0, 0);
				if (blink_state) buzzer_on();
				else             buzzer_off();
			}
			break;
		}

		_delay_ms(10);
	}
}