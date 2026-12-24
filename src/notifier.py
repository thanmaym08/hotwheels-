"""Telegram Bot API notifier."""

from __future__ import annotations

import html
from urllib.parse import quote

import requests

from src.state_store import AlertEvent

TELEGRAM_MAX_LEN = 4000


def format_price(value: float) -> str:
    """Format INR price cleanly without trailing .00 for whole numbers."""
    return f"₹{int(value)}" if value.is_integer() else f"₹{value:.2f}"


def format_alerts_message(address_name: str, query: str, alerts: list[AlertEvent]) -> str:
    """Build an HTML-formatted Telegram alert message."""
    count = len(alerts)
    safe_addr = html.escape(address_name)
    header = f"<b>Hot Wheels in stock on Blinkit at {safe_addr}! {count} new</b>\n"
    lines = [header]

    for event in alerts:
        p = event.product
        safe_name = html.escape(p.name)
        product_url = f"https://blinkit.com/prn/-/prid/{p.product_id}"
        price_str = format_price(p.price)
        extra = event.reason
        if event.previous_price is not None and event.reason in {"price drop", "new lowest price"}:
            extra = f"{event.reason}, was {format_price(event.previous_price)}"
        lines.append(f'- <a href="{product_url}">{safe_name}</a> <b>{price_str}</b> ({extra})')

    search_url = f"https://blinkit.com/s/?q={quote(query)}"
    lines.append(f'\n<a href="{search_url}">View all on Blinkit</a>')
    return "\n".join(lines)


class TelegramNotifier:
    """Sends alert messages to a Telegram chat via Bot API."""

    def __init__(self, bot_token: str, chat_id: str, timeout_seconds: float = 15.0) -> None:
        self.bot_token = bot_token
        self.chat_id = chat_id
        self.timeout_seconds = timeout_seconds

    def send_message(self, text: str) -> None:
        """Send an HTML message, splitting into chunks if it exceeds Telegram limits."""
        url = f"https://api.telegram.org/bot{self.bot_token}/sendMessage"
        chunks = [text[i : i + TELEGRAM_MAX_LEN] for i in range(0, len(text), TELEGRAM_MAX_LEN)]
        for chunk in chunks:
            resp = requests.post(
                url,
                json={
                    "chat_id": self.chat_id,
                    "text": chunk,
                    "parse_mode": "HTML",
                    "disable_web_page_preview": True,
                },
                timeout=self.timeout_seconds,
            )
            if not resp.ok:
                raise RuntimeError(f"Telegram API error {resp.status_code}: {resp.text}")
