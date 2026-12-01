# Run "make" to list the commands. test and e2e need Docker (Testcontainers).

.DEFAULT_GOAL := help

.PHONY: build
build: ## Build the connector bundle: target/connector-openfga-<version>.jar
	mvn -B clean package -DskipTests

.PHONY: test
test: ## Unit and integration tests (OpenFGA in Docker)
	mvn -B verify

.PHONY: e2e
e2e: ## End-to-end test: midPoint and OpenFGA in Docker
	mvn -B verify -Pe2e -Dtest=NONE -Dsurefire.failIfNoSpecifiedTests=false

.PHONY: help
help:
	@awk -F ':.*## ' '/^[a-z0-9-]+:.*## / {printf "%-8s %s\n", $$1, $$2}' $(MAKEFILE_LIST)
