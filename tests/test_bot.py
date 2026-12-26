"""Unit tests for Blinkit Hot Wheels stock & price alert bot."""

from __future__ import annotations

from bot import filter_products
from src.blinkit_client import Product, parse_price, parse_search_response
from src.notifier import format_alerts_message
from src.state_store import StateStore


def test_parse_price() -> None:
    assert parse_price("₹179") == 179.0
    assert parse_price("₹1,299") == 1299.0
    assert parse_price(None) is None
    assert parse_price("N/A") is None


def test_parse_search_response_filters_and_parses() -> None:
    payload = {
        "is_success": True,
        "response": {
            "snippets": [
                {"widget_type": "image_text_vr_type_header", "data": {"identity": {"id": "hdr"}}},
                {
                    "widget_type": "product_card_snippet_type_2",
                    "data": {
                        "product_id": "101",
                        "name": {"text": "Hot Wheels 1995 Mazda RX-7 Die Cast Car"},
                        "brand_name": {"text": "Hot Wheels"},
                        "normal_price": {"text": "₹299"},
                        "mrp": {"text": "₹299"},
                        "inventory": 3,
                        "is_sold_out": False,
                        "product_state": "available",
                    },
                },
                {
                    "widget_type": "product_card_snippet_type_2",
                    "data": {
                        "product_id": "102",
                        "name": {"text": "Hot Wheels Toyota AE86"},
                        "brand_name": {"text": "Hot Wheels"},
                        "normal_price": {"text": "₹179"},
                        "mrp": {"text": "₹179"},
                        "inventory": 0,
                        "is_sold_out": False,
                        "product_state": "out_of_stock",
                    },
                },
                {
                    "widget_type": "product_card_snippet_type_2",
                    "data": {
                        "product_id": "103",
                        "name": {"text": "Hot Wheels Dessert Drifter"},
                        "brand_name": {"text": "Hot Wheels"},
                        "normal_price": {"text": "₹179"},
                        "mrp": {"text": "₹179"},
                        "inventory": 0,
                        "is_sold_out": True,
                        "product_state": "coming_soon",
                    },
                },
                {
                    "widget_type": "product_card_snippet_type_2",
                    "data": {
                        "product_id": "104",
                        "name": {"text": "Hot Wheels Nissan Skyline"},
                        "brand_name": {"text": "Hot Wheels"},
                        "normal_price": {"text": "₹179"},
                        "mrp": {"text": "₹179"},
                        "inventory": 1,
                        "is_sold_out": False,
                        "product_state": "available",
                        "stepper_data_v2": {"max_count": 0},
                    },
                },
                {
                    "widget_type": "product_card_snippet_type_2",
                    "data": {
                        "product_id": "105",
                        "name": {"text": "Hot Wheels 89 Mazda Savanna RX-7 FC3S"},
                        "brand_name": {"text": "Hot Wheels"},
                        "normal_price": {"text": "₹179"},
                        "mrp": {"text": "₹179"},
                        "inventory": 2,
                        "is_sold_out": False,
                        "product_state": "coming_soon",
                        "cta": {"style": "atc_default", "count_type": "default"},
                        "stepper_data_v2": {"max_count": 2},
                    },
                },
            ]
        },
    }

    products = parse_search_response(payload)
    assert len(products) == 5
    assert products[0].product_id == "101"
    assert products[0].in_stock is True
    assert products[0].price == 299.0
    assert products[1].product_id == "102"
    assert products[1].in_stock is False
    assert products[2].product_id == "103"
    assert products[2].in_stock is False
    assert products[3].product_id == "104"
    assert products[3].in_stock is False
    assert products[4].product_id == "105"
    assert products[4].in_stock is True


def test_filter_products_brand_price_and_keywords() -> None:
    items = [
        Product("1", "Hot Wheels Mazda RX-7", "Hot Wheels", 299.0, 299.0, True, 2),
        Product("2", "Frendo Metal Die Cast Car", "Frendo", 99.0, 149.0, True, 5),
        Product("3", "Hot Wheels Mario Kart", "Hot Wheels", 799.0, 799.0, True, 1),
    ]
    filtered = filter_products(items, brand_filter=["hot wheels"], max_price=300)
    assert [p.product_id for p in filtered] == ["1"]

    kw_filtered = filter_products(items, brand_filter=["hot wheels"], include_keywords=["mario"])
    assert [p.product_id for p in kw_filtered] == ["3"]


def test_state_store_transitions_and_no_duplicates() -> None:
    store = StateStore(":memory:")
    p_in = Product("101", "Hot Wheels AE86", "Hot Wheels", 179.0, 179.0, True, 2)
    p_out = Product("101", "Hot Wheels AE86", "Hot Wheels", 179.0, 179.0, False, 0)
    p_drop = Product("101", "Hot Wheels AE86", "Hot Wheels", 149.0, 179.0, True, 2)

    # 1. First time seen in stock -> new arrival
    alerts1 = store.evaluate_and_update("Home", [p_in])
    assert len(alerts1) == 1
    assert alerts1[0].reason == "new arrival"

    # 2. Still in stock at same price -> no duplicate alert
    alerts2 = store.evaluate_and_update("Home", [p_in])
    assert alerts2 == []

    # 3. Goes out of stock -> no alert
    alerts3 = store.evaluate_and_update("Home", [p_out])
    assert alerts3 == []

    # 4. Comes back in stock -> back in stock
    alerts4 = store.evaluate_and_update("Home", [p_in])
    assert len(alerts4) == 1
    assert alerts4[0].reason == "back in stock"

    # 5. Price drops -> new lowest price
    alerts5 = store.evaluate_and_update("Home", [p_drop])
    assert len(alerts5) == 1
    assert alerts5[0].reason == "new lowest price"
    assert alerts5[0].previous_price == 179.0

    msg = format_alerts_message("Home", "hot wheels", alerts5)
    assert "Hot Wheels AE86" in msg
    assert "₹149" in msg
    assert "was ₹179" in msg
    store.close()
