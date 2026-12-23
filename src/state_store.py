"""SQLite-backed state store for tracking stock transitions and lowest prices."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
import sqlite3

from src.blinkit_client import Product


@dataclass(frozen=True)
class AlertEvent:
    """Represents an actionable stock or price alert for a product."""

    product: Product
    reason: str  # "new arrival" | "back in stock" | "price drop" | "new lowest price"
    previous_price: float | None = None
    lowest_price: float | None = None


class StateStore:
    """Persists seen product states per delivery address in SQLite."""

    def __init__(self, db_path: str = "state.db") -> None:
        self.conn = sqlite3.connect(db_path)
        self._init_schema()

    def _init_schema(self) -> None:
        self.conn.execute(
            """
            CREATE TABLE IF NOT EXISTS product_state (
                address_name TEXT NOT NULL,
                product_id TEXT NOT NULL,
                name TEXT NOT NULL,
                last_in_stock INTEGER NOT NULL,
                last_price REAL NOT NULL,
                lowest_price REAL NOT NULL,
                updated_at TEXT NOT NULL,
                PRIMARY KEY (address_name, product_id)
            )
            """
        )
        self.conn.commit()

    def evaluate_and_update(
        self,
        address_name: str,
        products: list[Product],
        alert_on_price_drop: bool = True,
    ) -> list[AlertEvent]:
        """Compare fetched products against stored state and return new alerts."""
        alerts: list[AlertEvent] = []
        now = datetime.now(timezone.utc).isoformat()

        for product in products:
            row = self.conn.execute(
                """
                SELECT last_in_stock, last_price, lowest_price
                FROM product_state
                WHERE address_name = ? AND product_id = ?
                """,
                (address_name, product.product_id),
            ).fetchone()

            if row is None:
                lowest_price = product.price
                if product.in_stock:
                    alerts.append(
                        AlertEvent(
                            product=product,
                            reason="new arrival",
                            lowest_price=lowest_price,
                        )
                    )
            else:
                prev_in_stock = bool(row[0])
                prev_price = float(row[1])
                prev_lowest = float(row[2])
                lowest_price = min(prev_lowest, product.price)

                if product.in_stock and not prev_in_stock:
                    alerts.append(
                        AlertEvent(
                            product=product,
                            reason="back in stock",
                            previous_price=prev_price,
                            lowest_price=lowest_price,
                        )
                    )
                elif product.in_stock and alert_on_price_drop and product.price < prev_price:
                    reason = "new lowest price" if product.price < prev_lowest else "price drop"
                    alerts.append(
                        AlertEvent(
                            product=product,
                            reason=reason,
                            previous_price=prev_price,
                            lowest_price=lowest_price,
                        )
                    )

            self.conn.execute(
                """
                INSERT INTO product_state (
                    address_name, product_id, name, last_in_stock, last_price, lowest_price, updated_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(address_name, product_id) DO UPDATE SET
                    name = excluded.name,
                    last_in_stock = excluded.last_in_stock,
                    last_price = excluded.last_price,
                    lowest_price = excluded.lowest_price,
                    updated_at = excluded.updated_at
                """,
                (
                    address_name,
                    product.product_id,
                    product.name,
                    int(product.in_stock),
                    product.price,
                    lowest_price,
                    now,
                ),
            )

        self.conn.commit()
        return alerts

    def close(self) -> None:
        """Close the SQLite connection."""
        self.conn.close()
