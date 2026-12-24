"""Blinkit search client using browser TLS impersonation."""

from __future__ import annotations

from dataclasses import dataclass
import re
from typing import Any
from urllib.parse import quote

import primp

BLINKIT_SEARCH_URL = "https://blinkit.com/v1/layout/search"
PRICE_RE = re.compile(r"[\d,]+(?:\.\d+)?")


@dataclass(frozen=True)
class Product:
    """Normalized Blinkit product listing."""

    product_id: str
    name: str
    brand: str
    price: float
    mrp: float | None
    in_stock: bool
    inventory: int


def parse_price(raw_price: str | int | float | None) -> float | None:
    """Extract a numeric INR price from Blinkit's formatted text (e.g. '₹179')."""
    if raw_price is None:
        return None
    if isinstance(raw_price, (int, float)):
        return float(raw_price)
    match = PRICE_RE.search(str(raw_price))
    if not match:
        return None
    return float(match.group(0).replace(",", ""))


def parse_search_response(payload: dict[str, Any]) -> list[Product]:
    """Parse Blinkit's /v1/layout/search JSON response into Product items."""
    snippets = payload.get("response", {}).get("snippets", [])
    products: list[Product] = []
    seen_ids: set[str] = set()

    for snippet in snippets:
        data = snippet.get("data")
        if not isinstance(data, dict):
            continue

        name_obj = data.get("name")
        name = name_obj.get("text") if isinstance(name_obj, dict) else None
        if not name:
            continue

        raw_id = data.get("product_id") or (data.get("identity") or {}).get("id")
        if not raw_id:
            continue
        product_id = str(raw_id)
        if product_id in seen_ids:
            continue
        seen_ids.add(product_id)

        price_obj = data.get("normal_price")
        mrp_obj = data.get("mrp")
        price = parse_price(price_obj.get("text") if isinstance(price_obj, dict) else None)
        mrp = parse_price(mrp_obj.get("text") if isinstance(mrp_obj, dict) else None)
        if price is None:
            continue

        brand_obj = data.get("brand_name")
        brand = brand_obj.get("text", "") if isinstance(brand_obj, dict) else ""

        inventory = int(data.get("inventory") or 0)
        is_sold_out = bool(data.get("is_sold_out", False))
        product_state = str(data.get("product_state") or "").lower()
        stepper_v2 = data.get("stepper_data_v2") or {}
        max_count = int(stepper_v2.get("max_count", inventory) if isinstance(stepper_v2, dict) else inventory)
        cart_item = ((data.get("atc_action") or {}).get("add_to_cart") or {}).get("cart_item") or {}
        unavail_qty = int(cart_item.get("unavailable_quantity") or 0)
        in_stock = (
            product_state == "available"
            and (not is_sold_out)
            and inventory > 0
            and max_count > 0
            and unavail_qty == 0
        )

        products.append(
            Product(
                product_id=product_id,
                name=name.strip(),
                brand=brand.strip(),
                price=price,
                mrp=mrp,
                in_stock=in_stock,
                inventory=inventory,
            )
        )

    return products


class BlinkitClient:
    """HTTP client for querying Blinkit product availability by coordinates."""

    def __init__(self, proxy_url: str | None = None, timeout_seconds: float = 15.0) -> None:
        self.timeout_seconds = timeout_seconds
        client_kwargs: dict[str, Any] = {
            "impersonate": "chrome_131",
            "impersonate_os": "windows",
            "timeout": timeout_seconds,
        }
        if proxy_url:
            client_kwargs["proxy"] = proxy_url
        self._client = primp.Client(**client_kwargs)

    def search_products(self, query: str, lat: float, lon: float) -> list[Product]:
        """Query Blinkit search for a given query and delivery coordinates."""
        encoded_query = quote(query)
        url = f"{BLINKIT_SEARCH_URL}?q={encoded_query}"
        headers = {
            "Accept": "application/json, text/plain, */*",
            "Accept-Language": "en-US,en;q=0.9",
            "lat": str(lat),
            "lon": str(lon),
            "app_client": "consumer_web",
            "platform": "desktop_web",
            "Referer": f"https://blinkit.com/s/?q={encoded_query}",
            "Origin": "https://blinkit.com",
        }
        response = self._client.post(url, headers=headers, json={})
        if response.status_code != 200:
            raise RuntimeError(
                f"Blinkit returned HTTP {response.status_code} (possible IP/rate-limit block)"
            )
        payload = response.json()
        if not payload.get("is_success"):
            raise RuntimeError("Blinkit API response had is_success=false")
        return parse_search_response(payload)
