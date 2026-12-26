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


def _collect_product_dicts(node: Any, out: list[dict[str, Any]]) -> None:
    """Recursively gather Blinkit product card dictionaries from nested layout nodes."""
    if isinstance(node, dict):
        if isinstance(node.get("name"), dict) and node.get("product_id"):
            out.append(node)
        for val in node.values():
            _collect_product_dicts(val, out)
    elif isinstance(node, list):
        for item in node:
            _collect_product_dicts(item, out)


def parse_search_response(payload: dict[str, Any]) -> list[Product]:
    """Parse Blinkit's /v1/layout/search JSON response into Product items."""
    snippets = payload.get("response", {}).get("snippets", [])
    candidates: list[dict[str, Any]] = []
    _collect_product_dicts(snippets, candidates)

    products: list[Product] = []
    seen_ids: set[str] = set()

    for data in candidates:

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
        cta_style = str((data.get("cta") or {}).get("style") or "").lower()
        overlay_str = str(data.get("overlay_text") or "").lower()
        blocked_by_cta = any(tok in cta_style for tok in ("notify", "coming", "disabled", "sold", "out_of_stock"))
        blocked_by_overlay = any(
            tok in overlay_str for tok in ("out of stock", "sold out", "currently unavailable")
        )
        # Blinkit longtail Hot Wheels often keep search product_state='coming_soon'
        # while live inventory > 0, max_count > 0, is_sold_out=False, and PDP allows Add to Cart.
        in_stock = (
            (not is_sold_out)
            and inventory > 0
            and max_count > 0
            and unavail_qty == 0
            and (not blocked_by_cta)
            and (not blocked_by_overlay)
            and product_state not in {"out_of_stock", "sold_out"}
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

    def search_products(self, query: str, lat: float, lon: float, max_pages: int = 12) -> list[Product]:
        """Query Blinkit search across paginated pages for a query and delivery coordinates."""
        encoded_query = quote(query)
        next_url: str | None = f"{BLINKIT_SEARCH_URL}?q={encoded_query}"
        headers = {
            "Accept": "application/json, text/plain, */*",
            "Accept-Language": "en-US,en;q=0.9",
            "lat": str(lat),
            "lon": str(lon),
            "cur_lat": str(lat),
            "cur_lon": str(lon),
            "app_client": "consumer_web",
            "platform": "desktop_web",
            "Referer": f"https://blinkit.com/s/?q={encoded_query}",
            "Origin": "https://blinkit.com",
        }
        all_products: list[Product] = []
        seen_ids: set[str] = set()
        page_count = 0

        while next_url and page_count < max_pages:
            page_count += 1
            url = next_url if next_url.startswith("http") else f"https://blinkit.com{next_url}"
            response = self._client.post(url, headers=headers, json={})
            if response.status_code != 200:
                raise RuntimeError(
                    f"Blinkit returned HTTP {response.status_code} (possible IP/rate-limit block)"
                )
            payload = response.json()
            if not payload.get("is_success"):
                raise RuntimeError("Blinkit API response had is_success=false")
            for prod in parse_search_response(payload):
                if prod.product_id not in seen_ids:
                    seen_ids.add(prod.product_id)
                    all_products.append(prod)
            next_url = (payload.get("response", {}).get("pagination") or {}).get("next_url") or None

        return all_products
