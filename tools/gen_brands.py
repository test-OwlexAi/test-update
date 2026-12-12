#!/usr/bin/env python3
"""Writes ui/theme/Brands.kt from Simple Icons SVGs (CC0, simpleicons.org).

Usage: gen_brands.py <folder with <slug>.svg files>
Each entry of BRANDS is (Kotlin name, slug, brand colour from simple-icons.json).
"""
import re, sys, os

BRANDS = [
    ("GitHub", "github", "181717"),
    ("HuggingFace", "huggingface", "FFD21E"),
    ("Cloudflare", "cloudflare", "F38020"),
    ("Stripe", "stripe", "635BFF"),
    ("Supabase", "supabase", "3FCF8E"),
    ("Linear", "linear", "5E6AD2"),
    ("Notion", "notion", "000000"),
    ("Brave", "brave", "FB542B"),
    ("DuckDuckGo", "duckduckgo", "DE5833"),
    ("Sentry", "sentry", "362D59"),
    ("Git", "git", "F03C2E"),
    ("Mcp", "modelcontextprotocol", "000000"),
    ("GitLab", "gitlab", "FC6D26"),
    ("Postman", "postman", "FF6C37"),
    ("ShadcnUi", "shadcnui", "000000"),
    ("NextJs", "nextdotjs", "000000"),
    ("Angular", "angular", "0F0F11"),
    ("Svelte", "svelte", "FF3E00"),
    ("Shopify", "shopify", "7AB55C"),
    ("Kubernetes", "kubernetes", "326CE5"),
    ("Socket", "socket", "C93CD7"),
    ("Prisma", "prisma", "2D3748"),
    ("Astro", "astro", "BC52EE"),
    ("Wikipedia", "wikipedia", "000000"),
    ("Arxiv", "arxiv", "B31B1B"),
    ("Markdown", "markdown", "000000"),
    ("Perplexity", "perplexity", "1FB8CD"),
    ("Kagi", "kagi", "FFB319"),
    ("YouTube", "youtube", "FF0000"),
    ("Neon", "neon", "34D59A"),
    ("PostgreSQL", "postgresql", "4169E1"),
    ("SQLite", "sqlite", "003B57"),
    ("MySQL", "mysql", "4479A1"),
    ("MongoDB", "mongodb", "47A248"),
    ("Redis", "redis", "FF4438"),
    ("Elasticsearch", "elasticsearch", "005571"),
    ("ClickHouse", "clickhouse", "FFCC01"),
    ("DuckDB", "duckdb", "FFF000"),
    ("Qdrant", "qdrant", "DC244C"),
    ("Neo4j", "neo4j", "4581C3"),
    ("Airtable", "airtable", "18BFFF"),
    ("Meilisearch", "meilisearch", "FF5CAA"),
    ("Upstash", "upstash", "00E9A3"),
    ("Appwrite", "appwrite", "FD366E"),
    ("PostHog", "posthog", "000000"),
    ("Netlify", "netlify", "000000"),
    ("Render", "render", "000000"),
    ("DigitalOcean", "digitalocean", "0080FF"),
    ("Atlassian", "atlassian", "0052CC"),
    ("Trello", "trello", "0052CC"),
    ("Asana", "asana", "F06A6A"),
    ("Todoist", "todoist", "E44332"),
    ("HubSpot", "hubspot", "FF7A59"),
    ("Intercom", "intercom", "6AFDEF"),
    ("Discord", "discord", "5865F2"),
    ("Mailgun", "mailgun", "F06B66"),
    ("PayPal", "paypal", "002991"),
    ("Square", "square", "3E4348"),
    ("Figma", "figma", "F24E1E"),
    ("Webflow", "webflow", "146EF5"),
    ("Contentful", "contentful", "2478CC"),
    ("ElevenLabs", "elevenlabs", "000000"),
    ("GoogleMaps", "googlemaps", "4285F4"),
    ("Mapbox", "mapbox", "000000"),
    ("Airbnb", "airbnb", "FF5A5F"),
    ("CircleCI", "circleci", "343434"),
    ("PagerDuty", "pagerduty", "06AC38"),
    ("Obsidian", "obsidian", "7C3AED"),
    ("DeepL", "deepl", "0F2B46"),
    ("N8n", "n8n", "FF91AC"),
    ("Linux", "linux", "FCC624"),
    ("Python", "python", "3776AB"),
    ("NodeJs", "nodedotjs", "5FA04E"),
    ("Jupyter", "jupyter", "F37626"),
]

folder = sys.argv[1]
out = os.path.join(os.path.dirname(__file__), "..", "app/src/main/java/com/owlex/ai/ui/theme/Brands.kt")
lines = [
    "package com.owlex.ai.ui.theme",
    "",
    "import androidx.compose.ui.graphics.Color",
    "import androidx.compose.ui.graphics.SolidColor",
    "import androidx.compose.ui.graphics.vector.ImageVector",
    "import androidx.compose.ui.graphics.vector.addPathNodes",
    "import androidx.compose.ui.unit.dp",
    "",
    "/**",
    " * Logos of the services connectors reach, from Simple Icons (CC0, simpleicons.org), with",
    " * each brand's own colour. Written by tools/gen_brands.py: do not edit by hand.",
    " */",
    "object Brands {",
    "    class Brand(val name: String, val color: Color, private val path: String) {",
    "        val icon: ImageVector by lazy {",
    "            ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)",
    "                .addPath(addPathNodes(path), fill = SolidColor(Color.Black))",
    "                .build()",
    "        }",
    "    }",
    "",
]
for name, slug, hexc in BRANDS:
    svg = open(os.path.join(folder, slug + ".svg")).read()
    d = re.search(r'<path d="([^"]+)"', svg).group(1)
    lines.append(f'    val {name} = Brand("{name}", Color(0xFF{hexc}), "{d}")')
lines.append("")
lines.append("    val all = listOf(" + ", ".join(n for n, _, _ in BRANDS) + ")")
lines.append("    fun byName(name: String?): Brand? = all.firstOrNull { it.name == name }")
lines.append("}")
open(out, "w").write("\n".join(lines) + "\n")
print("Wrote", len(BRANDS), "brands to", os.path.normpath(out))
