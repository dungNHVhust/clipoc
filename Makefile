VERSION ?= $(shell git describe --tags --always --dirty 2>/dev/null || echo dev)
LDFLAGS := -s -w -X main.version=$(VERSION)

.PHONY: all cli extension test vet clean

all: cli extension

cli:
	go build -trimpath -ldflags "$(LDFLAGS)" -o bin/clipoc ./cmd/clipoc

extension:
	mvn -q -B -f extension/pom.xml package
	mkdir -p bin && cp extension/target/clipoc-burp.jar bin/

test:
	go test ./...

vet:
	go vet ./...
	@test -z "$$(gofmt -l .)" || (echo "gofmt needed:"; gofmt -l .; exit 1)

clean:
	rm -rf bin dist extension/target
