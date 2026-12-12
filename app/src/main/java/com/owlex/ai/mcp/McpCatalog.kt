package com.owlex.ai.mcp

/**
 * Connectors a user can add with one tap. Remote ones are reached over HTTP (MCP
 * "Streamable HTTP"); local ones are programs that run inside the chat's or project's own
 * Linux and talk over stdin/stdout. Each has the service's own logo ([brand], see Brands).
 */
object McpCatalog {

    enum class Runtime(val label: String) { Node("Node.js"), Uv("Python (uv)"), Python("python3") }

    /**
     * Something the user types when adding a connector: a key that goes in an HTTP header
     * ([header] with [prefix]) or in an environment variable of a local program ([env]).
     */
    data class Field(
        val key: String,
        val label: String,
        val hint: String,
        val header: String? = null,
        val prefix: String = "",
        val env: String? = null,
        val required: Boolean = true,
        /** Where to get it. */
        val getAt: String? = null
    )

    /** The bar of fields on the Connectors page. */
    enum class Category(val label: String) {
        Development("Development"), Docs("Docs and knowledge"), Search("Search and web"), Data("Data"),
        Cloud("Cloud"), Productivity("Productivity"), Communication("Communication"), Commerce("Commerce and payments"),
        Finance("Finance"), Design("Design and content"), Ai("AI and media"), Travel("Maps and travel"), Utilities("Utilities")
    }

    enum class Tag(val label: String) { Popular("Popular"), Trending("Trending"), New("New") }

    data class Entry(
        val id: String,
        val name: String,
        val brand: String,
        val description: String,
        val url: String? = null,
        val command: String? = null,
        val runtime: Runtime? = null,
        val fields: List<Field> = emptyList(),
        val category: Category = Category.Utilities,
        /** How widely used, 0..100: the order of "Popular". */
        val pop: Int = 30,
        val trending: Boolean = false,
        val new: Boolean = false
    ) {
        val local: Boolean get() = command != null
        /** Works without the user typing a key. */
        val free: Boolean get() = fields.none { it.required }
        val tags: List<Tag> get() = listOfNotNull(
            Tag.Popular.takeIf { pop >= 70 }, Tag.Trending.takeIf { trending }, Tag.New.takeIf { new }
        )
    }

    private fun bearer(label: String, hint: String, getAt: String, required: Boolean = true) =
        Field("token", label, hint, header = "Authorization", prefix = "Bearer ", required = required, getAt = getAt)

    /** A key a local program reads from [env]. */
    private fun key(env: String, label: String, hint: String, getAt: String? = null, required: Boolean = true) =
        Field(env, label, hint, env = env, required = required, getAt = getAt)

    private fun remote(
        id: String, name: String, brand: String, category: Category, description: String, url: String,
        pop: Int = 30, trending: Boolean = false, new: Boolean = false, fields: List<Field> = emptyList()
    ) = Entry(id, name, brand, description, url = url, fields = fields, category = category, pop = pop, trending = trending, new = new)

    private fun node(
        id: String, name: String, brand: String, category: Category, description: String, command: String,
        pop: Int = 30, trending: Boolean = false, new: Boolean = false, fields: List<Field> = emptyList()
    ) = Entry(id, name, brand, description, command = command, runtime = Runtime.Node, fields = fields, category = category, pop = pop, trending = trending, new = new)

    private fun uv(
        id: String, name: String, brand: String, category: Category, description: String, command: String,
        pop: Int = 30, trending: Boolean = false, new: Boolean = false, fields: List<Field> = emptyList()
    ) = Entry(id, name, brand, description, command = command, runtime = Runtime.Uv, fields = fields, category = category, pop = pop, trending = trending, new = new)

    val entries: List<Entry> = listOf(
        // Development.
        remote("github", "GitHub", "GitHub", Category.Development, "Repositories, issues, pull requests, code search and Actions",
            "https://api.githubcopilot.com/mcp/", pop = 100,
            fields = listOf(bearer("Personal access token", "github_pat_…", "https://github.com/settings/personal-access-tokens"))),
        uv("git", "Git", "Git", Category.Development, "Read and change Git repositories in this Linux: status, diff, log, commit",
            "uvx mcp-server-git==2026.12.11", pop = 70),
        remote("linear", "Linear", "Linear", Category.Productivity, "Issues, projects and comments in your Linear workspace",
            "https://mcp.linear.app/mcp", pop = 75,
            fields = listOf(bearer("API key", "lin_api_…", "https://linear.app/settings/account/security"))),
        node("playwright", "Playwright", "", Category.Development, "Opens web pages in a real browser: click, type, read and test sites",
            "npx -y @playwright/mcp@0.0.87 --headless --isolated --browser chromium", pop = 85, trending = true),
        remote("postman", "Postman", "Postman", Category.Development, "Workspaces, collections, environments and APIs",
            "https://mcp.postman.com/minimal", pop = 45,
            fields = listOf(bearer("API key", "PMAK-…", "https://go.postman.co/settings/me/api-keys"))),
        remote("svelte", "Svelte", "Svelte", Category.Development, "Svelte and SvelteKit docs and a code checker",
            "https://mcp.svelte.dev/mcp", pop = 25, new = true),

        // Docs and knowledge.
        remote("context7", "Context7", "", Category.Docs, "Up-to-date docs and code examples of any library",
            "https://mcp.context7.com/mcp", pop = 95, trending = true,
            fields = listOf(Field("token", "API key (optional, for higher limits)", "ctx7sk-…", header = "CONTEXT7_API_KEY", required = false, getAt = "https://context7.com/dashboard"))),
        remote("deepwiki", "DeepWiki", "", Category.Docs, "Ask about any public GitHub repository and read its wiki",
            "https://mcp.deepwiki.com/mcp", pop = 70, trending = true),
        remote("gitmcp", "GitMCP", "GitHub", Category.Docs, "Docs and code of any GitHub project",
            "https://gitmcp.io/docs", pop = 40),
        remote("microsoft-learn", "Microsoft Learn", "", Category.Docs, "Official Microsoft and Azure documentation",
            "https://learn.microsoft.com/api/mcp", pop = 55),
        remote("aws-knowledge", "AWS Knowledge", "", Category.Docs, "AWS docs, best practices and what each region offers",
            "https://knowledge-mcp.global.api.aws", pop = 50),
        remote("cloudflare-docs", "Cloudflare Docs", "Cloudflare", Category.Docs, "Up-to-date answers from Cloudflare's documentation",
            "https://docs.mcp.cloudflare.com/mcp", pop = 40),
        remote("astro-docs", "Astro Docs", "Astro", Category.Docs, "The Astro framework's current documentation",
            "https://mcp.docs.astro.build/mcp", pop = 20),
        uv("wikipedia", "Wikipedia", "Wikipedia", Category.Docs, "Search and read Wikipedia articles in many languages",
            "uvx wikipedia-mcp==2.0.1", pop = 50),
        uv("arxiv", "arXiv", "Arxiv", Category.Docs, "Search and read research papers",
            "uvx arxiv-mcp-server==0.8.2", pop = 40),

        // Search and web.
        uv("duckduckgo", "DuckDuckGo", "DuckDuckGo", Category.Search, "Search the web and read pages, free and with no key",
            // With its browser backend: Chrome's TLS fingerprint, or DuckDuckGo blocks the searches.
            "uvx --from 'duckduckgo-mcp-server[browser]==0.7.0' duckduckgo-mcp-server", pop = 70),
        remote("exa", "Exa", "", Category.Search, "Search built for AI: web, code and companies",
            "https://mcp.exa.ai/mcp", pop = 75, trending = true),
        remote("apify", "Apify", "", Category.Search, "Thousands of ready scrapers: Google Maps, Instagram, Amazon and more",
            "https://mcp.apify.com", pop = 45,
            fields = listOf(bearer("API token", "apify_api_…", "https://console.apify.com/settings/integrations"))),
        uv("fetch", "Fetch", "Mcp", Category.Search, "Reads web pages as clean text",
            "uvx mcp-server-fetch==2026.12.11", pop = 60),
        node("youtube-transcript", "YouTube Transcripts", "YouTube", Category.Search, "Reads the transcript of a YouTube video",
            "npx -y @kimtaeyoon83/mcp-server-youtube-transcript@0.1.1", pop = 45),

        // Data.
        remote("supabase", "Supabase", "Supabase", Category.Data, "Databases, tables, SQL, edge functions and logs of your projects",
            "https://mcp.supabase.com/mcp", pop = 80,
            fields = listOf(bearer("Personal access token", "sbp_…", "https://supabase.com/dashboard/account/tokens"))),
        remote("neon", "Neon", "Neon", Category.Data, "Serverless Postgres: projects, branches and SQL",
            "https://mcp.neon.tech/mcp", pop = 55,
            fields = listOf(bearer("API key", "napi_…", "https://console.neon.tech/app/settings/api-keys"))),
        uv("sqlite", "SQLite", "SQLite", Category.Data, "A SQLite database in your Linux (/root/owly.db): tables, queries, notes",
            "uvx --with 'mcp<1.20' --with 'pydantic<2.12' mcp-server-sqlite==2025.4.25 --db-path /root/owly.db", pop = 50),
        uv("duckdb", "DuckDB", "DuckDB", Category.Data, "Fast SQL on CSV, Parquet and JSON files in your Linux",
            "uvx mcp-server-motherduck==1.1.1 --db-path :memory: --read-write", pop = 30),
        remote("posthog", "PostHog", "PostHog", Category.Data, "Product analytics, insights, feature flags and errors",
            "https://mcp.posthog.com/mcp", pop = 40, trending = true,
            fields = listOf(bearer("Personal API key", "phx_…", "https://app.posthog.com/settings/user-api-keys"))),

        // Cloud.
        remote("render", "Render", "Render", Category.Cloud, "Services, deploys, logs and databases on Render",
            "https://mcp.render.com/mcp", pop = 35,
            fields = listOf(bearer("API key", "rnd_…", "https://dashboard.render.com/u/settings#api-keys"))),

        // Productivity.
        node("excel", "Excel", "", Category.Productivity, "Read and write .xlsx sheets in your Linux",
            "npx -y @negokaz/excel-mcp-server@0.12.0", pop = 40),
        uv("word", "Word", "", Category.Productivity, "Create and edit .docx documents in your Linux",
            "uvx --from office-word-mcp-server==1.1.11 word_mcp_server", pop = 35),
        uv("markitdown", "MarkItDown", "Markdown", Category.Productivity, "Turns PDF, Word, Excel, PowerPoint and more into Markdown",
            "uvx --prerelease=allow markitdown-mcp==0.0.1a9", pop = 50, trending = true),
        remote("intercom", "Intercom", "Intercom", Category.Communication, "Conversations and contacts of your support inbox",
            "https://mcp.intercom.com/mcp", pop = 25,
            fields = listOf(bearer("Access token", "dG9r…", "https://app.intercom.com/a/apps/_/developer-hub"))),


        // Commerce and payments.
        remote("stripe", "Stripe", "Stripe", Category.Commerce, "Customers, payments, products, invoices and Stripe's docs",
            "https://mcp.stripe.com", pop = 70,
            fields = listOf(bearer("Secret or restricted key", "sk_… or rk_…", "https://dashboard.stripe.com/apikeys"))),

        // Finance.
        remote("coingecko", "CoinGecko", "", Category.Finance, "Live crypto prices, markets and history, free",
            "https://mcp.api.coingecko.com/mcp", pop = 40, trending = true),


        // AI and media.
        remote("huggingface", "Hugging Face", "HuggingFace", Category.Ai, "Search models, datasets, Spaces and papers",
            "https://huggingface.co/mcp", pop = 65,
            fields = listOf(bearer("Access token (optional)", "hf_…", "https://huggingface.co/settings/tokens", required = false))),
        node("sequential-thinking", "Sequential Thinking", "Mcp", Category.Ai, "Step-by-step thinking for hard problems",
            "npx -y @modelcontextprotocol/server-sequential-thinking@2.2.1", pop = 65),
        node("memory", "Memory", "Mcp", Category.Ai, "A knowledge graph Owly keeps between conversations",
            "npx -y @modelcontextprotocol/server-memory@2.2.3", pop = 60),

        // Maps and travel.
        node("airbnb", "Airbnb", "Airbnb", Category.Travel, "Search stays and read listings, no key",
            "npx -y @openbnb/mcp-server-airbnb@0.4.0 --ignore-robots-txt", pop = 40, trending = true),
        remote("kiwi", "Kiwi.com", "", Category.Travel, "Search flights and prices, no key",
            "https://mcp.kiwi.com", pop = 30, new = true),

        // Utilities.
        uv("time", "Time", "Mcp", Category.Utilities, "Current time and conversions between time zones",
            "uvx mcp-server-time==2026.12.5", pop = 50),
        uv("calculator", "Calculator", "Mcp", Category.Utilities, "Exact math, so numbers are never guessed",
            "uvx mcp-server-calculator==0.3.0", pop = 20)
    )

    fun byId(id: String): Entry? = entries.firstOrNull { it.id == id }

    /**
     * Local connectors install what they need as it was on this day (npm's "before", uv's
     * "exclude newer"), besides their own pinned versions: a new release of something they
     * use cannot break them. Moved forward when the catalog is tested again (tools/mcp-test).
     */
    const val FROZEN_AT = "2026-12-12T00:00:00Z"

    /** Installs [runtime] in a Linux if it is missing (any of the app's distros). */
    fun setupOf(runtime: Runtime): String = when (runtime) {
        // Node.js 20 or newer: the official build from nodejs.org (one download of about 30 MB);
        // apt's own only when the download fails: its nodejs and npm are hundreds of packages,
        // which took most of an hour in proot.
        Runtime.Node -> "${checkOf(runtime)} || { " +
            "command -v curl >/dev/null 2>&1 || { " + INSTALL.replace("PKGS", "curl ca-certificates") + " ; } ; " +
            "a=\$(uname -m); case \$a in aarch64|arm64) a=arm64;; x86_64|amd64) a=x64;; armv7l|armv8l) a=armv7l;; esac; " +
            "f=\$(curl -fsSL https://nodejs.org/dist/latest-v22.x/SHASUMS256.txt | grep -o \"node-v[0-9.]*-linux-\$a.tar.gz\" | head -n 1); " +
            "echo \"Downloading \$f\"; curl -fSL --progress-bar https://nodejs.org/dist/latest-v22.x/\$f | tar -xz -C /usr/local --strip-components=1 ; " +
            "hash -r; } ; ${checkOf(runtime)} || { " + INSTALL.replace("PKGS", "nodejs npm") + " ; } ; node -v"
        // Many images (Ubuntu, Debian slim) have no python3 at all: uv's own Python 3.12 becomes
        // python3, python, pip3 and pip, and pip may install into it.
        Runtime.Python -> "export PATH=/root/.local/bin:\$PATH; command -v python3 >/dev/null 2>&1 || { " +
            "uv python install 3.12 && P=\$(uv python find 3.12) && ln -sf \"\$P\" /usr/local/bin/python3 && ln -sf \"\$P\" /usr/local/bin/python && " +
            "rm -f \"\$(dirname \"\$P\")\"/../lib/python3.12/EXTERNALLY-MANAGED ; " +
            "printf '#!/bin/sh\\nexec python3 -m pip \"\$@\"\\n' > /usr/local/bin/pip3 && chmod +x /usr/local/bin/pip3 && ln -sf pip3 /usr/local/bin/pip ; }"
        Runtime.Uv -> "export PATH=/root/.local/bin:\$PATH; command -v uvx >/dev/null 2>&1 || { " +
            "command -v curl >/dev/null 2>&1 || { " + INSTALL.replace("PKGS", "curl ca-certificates") + " ; }; " +
            "curl -LsSf https://astral.sh/uv/install.sh | sh ; }; " +
            // When astral.sh cannot be reached or its installer fails: uv's own static build
            // straight from its GitHub releases.
            "command -v uvx >/dev/null 2>&1 || { a=\$(uname -m); case \$a in aarch64|arm64) t=uv-aarch64-unknown-linux-musl;; " +
            "x86_64|amd64) t=uv-x86_64-unknown-linux-musl;; *) t=uv-armv7-unknown-linux-musleabihf;; esac; mkdir -p /root/.local/bin && " +
            "curl -fSL --progress-bar https://github.com/astral-sh/uv/releases/latest/download/\$t.tar.gz | tar -xz -C /root/.local/bin --strip-components=1 ; }"
    }

    /** Is [runtime] there? Exits 0 when it is. */
    fun checkOf(runtime: Runtime): String = when (runtime) {
        Runtime.Node -> "command -v npx >/dev/null 2>&1 && [ \"\$(node -p 'process.versions.node.split(\".\")[0]' 2>/dev/null || echo 0)\" -ge 20 ]"
        Runtime.Uv -> "export PATH=/root/.local/bin:\$PATH; command -v uvx >/dev/null 2>&1"
        Runtime.Python -> "command -v python3 >/dev/null 2>&1"
    }

    private const val INSTALL = "export DEBIAN_FRONTEND=noninteractive; apt-get update && apt-get install -y PKGS"

    /** The version of [runtime] in a Linux, one line ("v22.12.0", "Python 3.12.8"). */
    fun versionOf(runtime: Runtime): String = when (runtime) {
        Runtime.Node -> "node -v"
        Runtime.Uv -> "export PATH=/root/.local/bin:\$PATH; uv --version"
        Runtime.Python -> "python3 --version"
    }

    /** Takes [runtime] away, so its setup installs it whole again. */
    fun removeOf(runtime: Runtime): String = when (runtime) {
        Runtime.Node -> "rm -rf /usr/local/bin/node /usr/local/bin/npm /usr/local/bin/npx /usr/local/bin/corepack /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/corepack"
        Runtime.Uv -> "rm -f /root/.local/bin/uv /root/.local/bin/uvx"
        Runtime.Python -> "rm -f /usr/local/bin/python3 /usr/local/bin/python /usr/local/bin/pip3 /usr/local/bin/pip"
    }

    /** Playwright's Chromium, the version Playwright's connector uses, with what it needs from apt. */
    const val PLAYWRIGHT = "1.66.0-alpha-2026-12-10"
    /** A broken or half-installed Chromium goes first, so it is downloaded whole again. */
    const val CHROMIUM_SETUP = "rm -rf /root/.cache/ms-playwright/chromium-* /root/.cache/ms-playwright/chromium_headless_shell-*; " +
        "npx -y playwright@$PLAYWRIGHT install --with-deps chromium"
    private const val CHROME = "C=\$(ls -d /root/.cache/ms-playwright/chromium-*/chrome-linux*/chrome 2>/dev/null | head -n 1); "
    /**
     * Chromium is there and really opens a page (a folder alone is not enough: a damaged one
     * stopped with "Error loading V8 startup snapshot file"). Checked once, then marked.
     */
    const val CHROMIUM_CHECK = CHROME + "[ -n \"\$C\" ] && { [ -f \"\${C%/*}/.owly-works\" ] || { [ -s \"\${C%/*}/v8_context_snapshot.bin\" ] && " +
        "timeout 120 \"\$C\" --headless --no-sandbox --disable-gpu --dump-dom 'data:text/html,<p>owly-ok</p>' 2>/dev/null | grep -q owly-ok && " +
        "touch \"\${C%/*}/.owly-works\"; }; }"
    /** Why Chromium does not start: its last lines, for the log. */
    const val CHROMIUM_WHY = CHROME + "[ -n \"\$C\" ] || { echo 'no chrome'; exit 0; }; ls -l \"\${C%/*}/v8_context_snapshot.bin\" 2>&1; " +
        "timeout 120 \"\$C\" --headless --no-sandbox --disable-gpu --dump-dom 'data:text/html,<p>x</p>' 2>&1 | grep -v -e dbus -e 'unrecognized flag' | tail -n 6"
    const val CHROMIUM_VERSION = "ls -d /root/.cache/ms-playwright/chromium-* 2>/dev/null | head -n 1 | sed 's/.*chromium-/build /'"
}
