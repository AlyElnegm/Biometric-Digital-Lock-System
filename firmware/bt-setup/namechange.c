#define F_CPU 1000000UL
#include <avr/io.h>
#include <util/delay.h>

void uart_init_9600(void) {
	UCSRA = (1 << U2X);
	UBRRH = 0;
	UBRRL = 12;
	UCSRB = (1 << TXEN);
	UCSRC = (1 << URSEL) | (1 << UCSZ1) | (1 << UCSZ0);
}

void uart_send_str(const char *s) {
	while (*s) {
		while (!(UCSRA & (1 << UDRE)));
		UDR = *s++;
	}
}

int main(void) {
	uart_init_9600();
	_delay_ms(2000);                  // Wait for HC-06 boot

	uart_send_str("AT+NAMEDigital_Lock"); // No \r or \n
	_delay_ms(2000);                  // Wait for HC-06 command timeout

	uart_send_str("AT+PIN2026");      // Sets new 4-digit pairing PIN
	_delay_ms(2000);

	while (1);                        // Done — re-flash your main lock code
}