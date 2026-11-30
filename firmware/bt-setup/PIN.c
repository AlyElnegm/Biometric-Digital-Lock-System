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
		_delay_ms(2);
	}
}

int main(void) {
	uart_init_9600();
	_delay_ms(1500);

	uart_send_str("AT+PIN2026");
	_delay_ms(1500);

	uart_send_str("AT+PSWD2026");
	_delay_ms(1500);

	uart_send_str("AT+PASS2026");
	_delay_ms(1500);

	while (1);
}