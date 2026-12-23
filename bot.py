"""Blinkit Hot Wheels stock & price alert bot."""

from __future__ import annotations

import argparse
import logging
import os
from pathlib import Path
import random
import signal
import sys
import time
from typing import Any

from dotenv import load_dotenv
import yaml

from src.blinkit_client import BlinkitClient, Product
from src.notifier import TelegramNotifier, format_alerts_message
from src.state_store import StateStore

MIN_POLL_INTERVAL_SECONDS = 45

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(message)s",
)
logger = logging.getLogger("hotwheels-bot")


def load_config(config_path: str) -> dict[str, Any]:
    """Load and validate YAML configuration."""
    path = Path(config_path)
    if not path.exists():
        raise FileNotFoundError(
            f"Config file not found at '{config_path}'. Copy config.example.yaml to config.yaml first."
        )
    with path.open("r", encoding="utf-8") as f:
        cfg = yaml.safe_load(f) or {}
    if not cfg.get("addresses"):
        raise ValueError("config.yaml must define at least one address under 'addresses'.")
    return cfg


def filter_products(
    products: list[Product],
    brand_filter: list[str] | None = None,
    max_price: float | None = None,
    include_keywords: list[str] | None = None,
) -> list[Product]:
    """Filter products by brand/title terms, optional max price, and optional keywords."""
    brand_terms = [t.lower() for t in (brand_filter or []) if t.strip()]
    kw_terms = [k.lower() for k in (include_keywords or []) if k.strip()]

    matched: list[Product] = []
    for p in products:
        haystack = f"{p.brand} {p.name}".lower()
        if brand_terms and not any(term in haystack for term in brand_terms):
            continue
        if max_price is not None and p.price > float(max_price):
            continue
        if kw_terms and not any(kw in haystack for kw in kw_terms):
            continue
        matched.append(p)
    return matched


def run_check_cycle(
    cfg: dict[str, Any],
    client: BlinkitClient,
    store: StateStore,
    notifier: TelegramNotifier | None,
    dry_run: bool = False,
) -> int:
    """Run one polling pass across all configured addresses. Returns total alerts triggered."""
    query = str(cfg.get("query", "hot wheels"))
    brand_filter = cfg.get("brand_filter", ["hot wheels"])
    max_price = cfg.get("max_price")
    include_keywords = cfg.get("include_keywords", [])
    alert_on_price_drop = bool(cfg.get("alert_on_price_drop", True))

    total_alerts = 0
    for addr in cfg["addresses"]:
        name = str(addr["name"])
        lat = float(addr["lat"])
        lon = float(addr["lon"])

        try:
            raw_products = client.search_products(query=query, lat=lat, lon=lon)
        except Exception as exc:
            logger.error("Failed querying Blinkit for '%s': %s", name, exc)
            continue

        filtered = filter_products(
            raw_products,
            brand_filter=brand_filter,
            max_price=max_price,
            include_keywords=include_keywords,
        )
        alerts = store.evaluate_and_update(
            address_name=name,
            products=filtered,
            alert_on_price_drop=alert_on_price_drop,
        )

        in_stock_count = sum(1 for p in filtered if p.in_stock)
        logger.info(
            "Address '%s': %d matched (%d in stock), %d new alert(s).",
            name,
            len(filtered),
            in_stock_count,
            len(alerts),
        )

        if alerts:
            total_alerts += len(alerts)
            msg = format_alerts_message(address_name=name, query=query, alerts=alerts)
            if dry_run or notifier is None:
                logger.info("DRY RUN alert:\n%s", msg)
            else:
                try:
                    notifier.send_message(msg)
                except Exception as exc:
                    logger.error("Failed sending Telegram alert for '%s': %s", name, exc)

    return total_alerts


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Blinkit Hot Wheels stock & price alert bot")
    parser.add_argument("--once", action="store_true", help="Run a single check and exit")
    parser.add_argument("--dry-run", action="store_true", help="Print alerts instead of sending to Telegram")
    args = parser.parse_args(argv)

    load_dotenv()

    config_path = os.getenv("CONFIG_PATH", "config.yaml")
    db_path = os.getenv("STATE_DB_PATH", "state.db")
    proxy_url = os.getenv("PROXY_URL") or None
    bot_token = os.getenv("TELEGRAM_BOT_TOKEN", "").strip()
    chat_id = os.getenv("TELEGRAM_CHAT_ID", "").strip()

    if not args.dry_run and (not bot_token or not chat_id):
        logger.error("TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID must be set (unless using --dry-run).")
        return 1

    cfg = load_config(config_path)
    poll_interval = max(int(cfg.get("poll_interval_seconds", 60)), MIN_POLL_INTERVAL_SECONDS)

    client = BlinkitClient(proxy_url=proxy_url)
    store = StateStore(db_path=db_path)
    notifier = None if args.dry_run else TelegramNotifier(bot_token=bot_token, chat_id=chat_id)

    running = True

    def _handle_signal(signum: int, _frame: Any) -> None:
        nonlocal running
        logger.info("Received signal %s, shutting down...", signum)
        running = False

    signal.signal(signal.SIGINT, _handle_signal)
    signal.signal(signal.SIGTERM, _handle_signal)

    try:
        while running:
            run_check_cycle(cfg, client, store, notifier, dry_run=args.dry_run)
            if args.once or not running:
                break
            jitter = random.uniform(0.0, 5.0)
            time.sleep(poll_interval + jitter)
    finally:
        store.close()

    return 0


if __name__ == "__main__":
    sys.exit(main())
