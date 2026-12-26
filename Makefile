.PHONY: all
all:

.PHONY: lint
lint:
	clj-kondo --lint src

.PHONY: server
server:
	pnpm exec shadow-cljs server

.PHONY: watch
watch:
	pnpm exec shadow-cljs watch :frontend :backend :test-frontend :test-backend :test-lib :portfolio

.PHONY: repl
repl:
	clj -M:dev:repl

.PHONY: update
update:
	clojure -Sdeps '{:deps {com.github.liquidz/antq {:mvn/version "RELEASE"}}}' -M -m antq.core --upgrade --force

.PHONY: generate-spectrum-colors
generate-spectrum-colors:
	pnpm exec node tools/generate-spectrum-colors/index.mjs

.PHONY: build-css
build-css:
	${MAKE} generate-spectrum-colors
	pnpm exec postcss resources/public/css/main.css -o resources-dev/public/dist/css/main.css

.PHONY: watch-css
watch-css:
	pnpm exec postcss resources/public/css/main.css -o resources-dev/public/dist/css/main.css --watch

.PHONY: release-frontend
release-frontend:
	pnpm exec shadow-cljs release frontend --force-spawn

.PHONY: release-backend
release-backend:
	pnpm exec shadow-cljs release backend --force-spawn

.PHONY: release
release:
	${MAKE} release-frontend
	${MAKE} release-backend

.PHONY: dist-css
dist-css:
	${MAKE} generate-spectrum-colors
	pnpm exec postcss resources/public/css/main.css -o resources/public/dist/css/main.css

.PHONY: dist
dist:
	${MAKE} dist-css
	${MAKE} release

.PHONY: test-frontend
test-frontend:
	pnpm exec shadow-cljs compile test-frontend
	node tools/run-browser-tests/index.mjs target/test/frontend

.PHONY: test-backend
test-backend:
	pnpm exec shadow-cljs compile test-backend --config-merge '{:autorun false}'
	node target/test/backend/test.js

.PHONY: test-lib
test-lib:
	pnpm exec shadow-cljs compile test-lib --config-merge '{:autorun false}'
	node target/test/lib/test.js

.PHONY: test
test:
	pnpm exec shadow-cljs compile test-lib test-backend test-frontend --config-merge '{:autorun false}'
	node target/test/lib/test.js
	node target/test/backend/test.js
	node tools/run-browser-tests/index.mjs target/test/frontend

.PHONY: run-backend
run-backend:
	pnpm exec node resources-dev/backend/main.js

.PHONY: validate-graphql
validate-graphql:
	pnpm exec node tools/validate-graphql/validate.mjs

.PHONY: generate-possible-types
generate-possible-types:
	pnpm exec node tools/generate-possible-types/index.mjs

.PHONY: format
format:
	pnpm exec node tools/sort-tailwind-classes/index.mjs src

### CI targets

.PHONY: ci-backend
ci-backend:
	clojure -P
	${MAKE} lint

.PHONY: ci-frontend
ci-frontend:
	pnpm install --frozen-lockfile

.PHONY: ci-integration
ci-integration:
	${MAKE} lint
	${MAKE} ci-frontend
	${MAKE} validate-graphql
	${MAKE} test

.PHONY: clean
clean:
	rm -rf target .shadow-cljs .cpcache resources-dev/public/dist resources-dev/backend resources-portfolio/public/js
