<p align="center"><img src="docs/assets/banner.png" alt="ccboard: A dashboard for viewing Claude Code sessions and messages" width="880"></p>

<p align="center"><strong>A dashboard for viewing Claude Code sessions and messages</strong></p>

<p align="center"><a href="https://github.com/conao3/clojure-ccboard/actions/workflows/ci.yml"><img src="https://github.com/conao3/clojure-ccboard/actions/workflows/ci.yml/badge.svg?branch=master" alt="CI"></a> <a href="https://github.com/conao3/clojure-ccboard/releases"><img src="https://img.shields.io/github/v/tag/conao3/clojure-ccboard" alt="Latest tag"></a> <a href="LICENSE"><img src="https://img.shields.io/github/license/conao3/clojure-ccboard" alt="License"></a> <a href="https://github.com/conao3/clojure-ccboard/stargazers"><img src="https://img.shields.io/github/stars/conao3/clojure-ccboard?style=flat" alt="GitHub stars"></a></p>

<p align="center"><a href="#features">Features</a> | <a href="#installation">Installation</a> | <a href="#development">Development</a> | <a href="#license">License</a></p>

<h1>ccboard</h1>

A dashboard for viewing Claude Code sessions and messages, built with ClojureScript and Apollo GraphQL.

## Overview

ccboard (Claude Code Dashboard) provides a web interface for browsing and analyzing Claude Code sessions. The frontend is built with ClojureScript and Reagent, while the backend uses Express with Apollo Server to expose a GraphQL API.

## Features

- Browse Claude Code sessions and conversations
- View detailed message history with syntax highlighting
- Modern UI with Adobe Spectrum design tokens
- GraphQL API with forward and backward pagination for session messages

## Requirements

- Node.js 22.18 or higher in the 22.x line, 24.x, or 26 or higher
- pnpm (package manager)
- Java (for ClojureScript compilation)

## Installation

Install the package globally from npm:

```bash
npm install -g @conao3/ccboard
```

Or run directly with npx:

```bash
npx @conao3/ccboard
```

Pick a project and a session in the sidebar to read its messages:

![Session view with the project list, the session list, and the messages, tool calls, and edit diff of the selected session](images/session.png)

The code button that appears when you hover over a message opens its raw data, which you can copy as YAML or JSON:

![Raw data dialog of a message with the YAML and JSON copy buttons](images/raw-message.png)

The screenshots show demo data in the dark theme.

## Server configuration

The HTTP server binds to `127.0.0.1` by default when `HOST` is unset or empty.
To allow LAN access on all IPv4 interfaces, run `HOST=0.0.0.0 npx @conao3/ccboard`.
Only do this on a trusted network because other devices may be able to read your session messages.

GraphQL accepts requests without `Origin` and browser origins matching `Host` or
the first `X-Forwarded-Host`. Proxies should overwrite that header. Development
also allows `localhost` and `127.0.0.1` on any port. Set `CCBOARD_ALLOWED_ORIGINS`
to a comma-separated list of extra origins such as `https://ui.example.com,http://localhost:8000`.

## Reading session messages with GraphQL

Use `first` and `after` to read forward, or `last` and `before` to read the latest
messages first and then page toward the start of the session. Messages within each
page are always returned in transcript order. Cursors are exclusive: pass the
previous page's `startCursor` as `before` to get the preceding page. If neither
`first` nor `last` is provided, the API returns the first 20 messages within the
requested bounds.

For example, this query looks up a session by its GraphQL ID and returns up to 10
messages immediately before the supplied cursor (or the last 10 if it is omitted):

```graphql
query SessionTail($session: ID!, $before: String) {
  node(id: $session) {
    ... on Session {
      messages(last: 10, before: $before) {
        edges { cursor node { id messageId } }
        pageInfo { hasPreviousPage startCursor }
      }
    }
  }
}
```

## Development

### Quick Start

Run the following commands in separate terminals:

```bash
make server          # Start shadow-cljs server
make watch           # Start watch builds
make watch-css       # Watch CSS changes
make run-backend     # Start backend server
```

Then open http://localhost:8000/ in your browser.

### Available Commands

| Command | Description |
|---------|-------------|
| `make server` | Start shadow-cljs server |
| `make watch` | Start watch builds for frontend, backend, and tests |
| `make watch-css` | Watch CSS changes |
| `make run-backend` | Start backend server |
| `make build-css` | Build CSS with PostCSS |
| `make repl` | Start Clojure REPL |
| `make test` | Run all tests |
| `make test-frontend` | Run frontend tests |
| `make test-backend` | Run backend tests |
| `make test-lib` | Run shared library tests |
| `make release` | Build release for frontend and backend |
| `make clean` | Clean build artifacts |
| `make update` | Update dependencies |

### Development URLs

| URL | Description |
|-----|-------------|
| http://localhost:8000/ | Frontend application |
| http://localhost:4000/admin/apollo | Apollo Sandbox |
| http://localhost:8000/admin/graphiql.html | GraphiQL IDE |
| http://localhost:9630/ | shadow-cljs UI |
| http://localhost:9500/ | Portfolio (component library) |
| http://localhost:9100/ | Test runner |

### Port Reference

| Port | Service |
|------|---------|
| 8000 | Frontend dev server (shadow-cljs) |
| 4000 | Backend API server (Express + Apollo) |
| 9630 | shadow-cljs UI |
| 9500 | Portfolio |
| 9100 | Test runner |

In development, requests to `/api/*` on port 8000 are proxied to port 4000.

## Styling

This project uses [Adobe Spectrum Design Tokens](https://github.com/adobe/spectrum-design-data) integrated with Tailwind CSS. The tokens provide a consistent color system and are automatically converted to CSS custom properties.

### Color System

Colors follow a semantic naming convention:

| Category | Purpose |
|----------|---------|
| `neutral` | Default UI elements |
| `accent` | Primary actions and links |
| `informative` | Information messages |
| `negative` | Errors and destructive actions |
| `positive` | Success messages |
| `notice` | Warnings |
| `disabled` | Disabled states |

Each category provides:

- `*-content` for text colors
- `*-background` for background colors
- `*-visual` for icons and indicators

### Usage Examples

```clojure
;; Text colors
:p.text-neutral-content          ; Default text
:p.text-accent-content           ; Accent text
:p.text-negative-content         ; Error text

;; Background colors
:div.bg-accent-background        ; Primary button
:div.bg-negative-background      ; Error state
:div.bg-positive-background      ; Success state

;; Background layers
:div.bg-background-base          ; Base background
:div.bg-background-layer-1       ; Elevated layer
:div.bg-background-elevated      ; Modal background
```

### Available Colors

Base palette colors (scales from 100-1600):

- gray, blue, red, orange, yellow, green
- cyan, indigo, purple, fuchsia, magenta, pink
- turquoise, seafoam, celery, chartreuse
- brown, cinnamon, silver

To regenerate color tokens:

```bash
make generate-spectrum-colors
```

For the complete color reference, see the [Spectrum Design Tokens Viewer](https://opensource.adobe.com/spectrum-design-data/s2-tokens-viewer).

## Releasing

```sh
gh workflow run release.yml --ref master -f version_bump=patch
```

The `Release` workflow bumps the version in `package.json`, runs `make dist`, pushes the version commit and the tag `vX.Y.Z` to `master`, publishes `@conao3/ccboard` to npm with trusted publishing, and creates the GitHub Release. If a job after the tag push fails, re-run the failed jobs of the same run.

## License

Apache-2.0
