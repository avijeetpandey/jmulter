# JMulter

> A streaming, O(1)-memory `multipart/form-data` parser for Java — the Java equivalent of Node.js's [multer](https://github.com/expressjs/multer).

[![Java](https://img.shields.io/badge/Java-17%2B-blue)](#)
[![Tests](https://img.shields.io/badge/tests-92%20passing-brightgreen)](#)

---

## Table of Contents

1. [Overview](#overview)
2. [Architecture](#architecture)
3. [How O(1) Streaming is Achieved](#how-o1-streaming-is-achieved)
4. [Design Patterns](#design-patterns)
5. [Quick Start](#quick-start)
6. [Configuration Reference](#configuration-reference)
7. [Storage Engines](#storage-engines)
8. [File Filtering](#file-filtering)
9. [Limits & Security](#limits--security)
10. [Transactional Cleanup](#transactional-cleanup)
11. [Exception Hierarchy](#exception-hierarchy)
12. [Integrating with Frameworks](#integrating-with-frameworks)
13. [Project Structure](#project-structure)
14. [Building and Testing](#building-and-testing)

---

## Overview

JMulter parses raw `multipart/form-data` HTTP payloads **without ever loading an entire file into heap memory**. It surfaces text fields as `String` values and routes each file part through a pluggable **storage engine** that streams bytes directly to their final destination (disk, memory, S3, …) in fixed-size chunks.

The API surface mirrors multer's philosophy: zero boilerplate for the common case, full control when you need it.

```java
// Build once, reuse across requests (thread-safe)
JMulter jMulter = JMulter.builder()
        .storageEngine(new DiskStorageEngine(Path.of("/uploads")))
        .limits(JMulterLimits.builder().fileSizeLimit(10 * 1024 * 1024).build())
        .fileFilter(md -> "application/pdf".equals(md.contentType()))
        .build();

// Per-request
JMulterResult result = jMulter.parse(request.getInputStream(), boundary);
String title   = result.field("title");
ProcessedFile f = result.firstFile("document");
```

---

## Architecture

```
┌──────────────────────────────────────────────────────────────────┐
│                          HTTP Layer                              │
│        (Servlet / Netty / Spring / any raw InputStream)          │
└───────────────────────────┬──────────────────────────────────────┘
                            │ InputStream + boundary
                            ▼
┌──────────────────────────────────────────────────────────────────┐
│                         JMulter  (Facade)                        │
│   • Fluent Builder configures engine, limits, filter, charset    │
│   • Owns the transactional-cleanup rollback logic                │
└────────────┬─────────────────────────────┬───────────────────────┘
             │                             │
             ▼                             ▼
┌────────────────────────┐   ┌─────────────────────────────────────┐
│    MultipartParser     │   │          StorageEngine              │
│  • drives the stream   │   │   (Strategy Pattern — pluggable)    │
│  • enforces all limits │   ├─────────────────┬───────────────────┤
│  • applies file filter │   │ MemoryStorage   │  DiskStorage      │
└────────┬───────────────┘   │ (byte[] heap)   │  (streaming I/O)  │
         │                   └─────────────────┴───────────────────┘
         ▼
┌────────────────────────┐
│    MultipartStream     │
│  • boundary detection  │
│  • O(1) byte buffer    │
│  • header parsing      │
└────────────────────────┘
         │
         ▼
┌────────────────────────┐
│  BoundedInputStream    │
│  • byte-count enforcer │
│  • throws on breach    │
└────────────────────────┘
```

### Package layout

| Package | Responsibility |
|---|---|
| `io.jmulter.core` | `JMulter` facade and `JMulterResult` |
| `io.jmulter.config` | `JMulterLimits` record + builder |
| `io.jmulter.parser` | `MultipartParser`, `MultipartStream`, `PartHandler` |
| `io.jmulter.io` | `BoundedInputStream` |
| `io.jmulter.storage` | `StorageEngine`, `MemoryStorageEngine`, `DiskStorageEngine` |
| `io.jmulter.model` | `ProcessedFile`, `PartMetadata`, `StoredReference` (sealed) |
| `io.jmulter.exception` | `JMulterException` hierarchy |
| `io.jmulter.example` | `JMulterExampleApplication` |

---

## How O(1) Streaming is Achieved

Standard libraries buffer entire files. JMulter does not.

### The boundary scanner

`MultipartStream.PartBodyStream` exposes each part body as an `InputStream` that **terminates exactly at the next MIME boundary**. It does this by holding back at most `delimiter.length` bytes in a small fixed array while scanning for the delimiter — a technique analogous to the Knuth-Morris-Pratt prefix-function approach:

```
Stream:   ...body bytes... \r\n--BOUNDARY\r\n ...next part...
                            ▲ held back  ▲
                     (≤ delimiter.length bytes)
```

At any moment the scanner holds `O(delimiter.length)` bytes — a constant independent of file size.

### The storage engine contract

`StorageEngine.handleFile` receives a live `InputStream` (not a `byte[]`). Both built-in engines honour this:

- **`DiskStorageEngine`** uses a 16 KB write buffer and a try-with-resources `OutputStream`. Neither the part body nor the whole file is ever in memory simultaneously.
- **`MemoryStorageEngine`** is the intentional exception: it buffers the whole file into a `byte[]`, which is the point. Use it only when in-memory access is required (e.g. unit tests, tiny payloads).

### The bounded guard

`BoundedInputStream` wraps the part body and increments a counter on every read. The moment `count > limit`, it throws `SizeLimitExceededException` *before* returning the offending bytes to the storage engine — preventing any downstream code from ever materialising an over-limit payload.

---

## Design Patterns

### Strategy Pattern — Storage Engines

`StorageEngine` is a two-method interface. The storage strategy is injected at construction time and can be replaced without touching any other class:

```java
// Swap from disk to memory (e.g. for tests)
JMulter.builder().storageEngine(new MemoryStorageEngine()).build();

// Or bring your own (e.g. S3)
JMulter.builder().storageEngine(new S3StorageEngine(s3Client, bucket)).build();
```

### Builder Pattern — Configuration

`JMulter` and `JMulterLimits` are both configured through fluent builders. Neither class has a public constructor, ensuring all instances are fully configured:

```java
JMulterLimits limits = JMulterLimits.builder()
        .fileSizeLimit(5 * 1024 * 1024)
        .maxFiles(10)
        .maxFields(50)
        .build();

JMulter jm = JMulter.builder()
        .storageEngine(new DiskStorageEngine(uploadPath))
        .limits(limits)
        .fileFilter(md -> md.contentType() != null && md.contentType().startsWith("image/"))
        .build();
```

### Facade Pattern — JMulter

`JMulter.parse()` is the single entry point. It hides the multi-step pipeline (stream → parser → limits → filter → storage → rollback) behind one method call:

```java
JMulterResult result = jm.parse(inputStream, boundary);
```

### Sealed Hierarchy — StoredReference

`StoredReference` is a `sealed` interface with exactly two permitted implementations, enabling exhaustive pattern matching at the call site:

```java
switch (file.reference()) {
    case StoredReference.Memory mem -> process(mem.bytes());
    case StoredReference.Disk   disk -> process(disk.path());
    // Compiler guarantees exhaustiveness — no default needed
}
```

---

## Quick Start

### 1. Disk storage — save everything

```java
JMulter jMulter = JMulter.builder()
        .storageEngine(new DiskStorageEngine(Path.of("/var/uploads")))
        .build();

JMulterResult result = jMulter.parse(inputStream, boundary);

for (ProcessedFile file : result.files()) {
    Path path = ((StoredReference.Disk) file.reference()).path();
    System.out.println("Saved: " + path + "  (" + file.size() + " bytes)");
}
```

### 2. Memory storage — byte array access

```java
JMulter jMulter = JMulter.builder()
        .storageEngine(new MemoryStorageEngine())
        .build();

JMulterResult result = jMulter.parse(inputStream, boundary);

ProcessedFile avatar = result.firstFile("avatar");
byte[] bytes = ((StoredReference.Memory) avatar.reference()).bytes();
```

### 3. PDF-only filter with size limits

```java
JMulter jMulter = JMulter.builder()
        .storageEngine(new DiskStorageEngine(uploadDir))
        .limits(JMulterLimits.builder()
                .fileSizeLimit(10L * 1024 * 1024)   // 10 MiB
                .maxFiles(3)
                .maxFields(10)
                .maxRequestSize(25L * 1024 * 1024)  // 25 MiB total
                .build())
        .fileFilter(md -> "application/pdf".equals(md.contentType()))
        .build();
```

### 4. Extract boundary from Content-Type

```java
// Content-Type: multipart/form-data; boundary=----WebKitFormBoundary7MA4YWxk
String contentType = request.getHeader("Content-Type");
String boundary = Arrays.stream(contentType.split(";"))
        .map(String::trim)
        .filter(s -> s.startsWith("boundary="))
        .map(s -> s.substring("boundary=".length()))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("No boundary in Content-Type"));

JMulterResult result = jMulter.parse(request.getInputStream(), boundary);
```

---

## Configuration Reference

### `JMulterLimits` fields

| Field | Default | Description |
|---|---|---|
| `fileSizeLimit` | unlimited | Maximum bytes for any single file part |
| `maxFiles` | unlimited | Maximum number of file parts |
| `maxFields` | unlimited | Maximum number of non-file (text) fields |
| `fieldSizeLimit` | 1 MiB | Maximum bytes for a single text field value |
| `fieldNameSizeLimit` | 100 | Maximum length (bytes) of a field name |
| `maxParts` | unlimited | Maximum total parts (files + fields) |
| `maxHeaderSize` | 16 KiB | Maximum bytes for one part's header block |
| `maxRequestSize` | unlimited | Maximum total bytes for the whole request body |

---

## Storage Engines

### `DiskStorageEngine`

Streams directly to the filesystem. Filename security is built in:

- Client filenames are **never used as paths** — only a sanitized extension is carried over.
- Every generated path is **normalized and verified** to remain inside the destination directory, defeating `../../` traversal.
- Partial files are **self-cleaned** on failure (RuntimeException or IOException mid-write).

```java
// Default: UUID-based filenames, e.g. "a1b2c3d4-...-ef56.pdf"
new DiskStorageEngine(Path.of("/uploads"))

// Custom filename strategy
new DiskStorageEngine(Path.of("/uploads"),
        metadata -> metadata.fieldName() + "_" + System.nanoTime())
```

### `MemoryStorageEngine`

Buffers each file into an immutable `byte[]` (defensive copy on construction and access):

```java
new MemoryStorageEngine()
```

### Custom Storage Engine

Implement the two-method `StorageEngine` interface:

```java
public class S3StorageEngine implements StorageEngine {
    @Override
    public ProcessedFile handleFile(PartMetadata metadata, InputStream content) throws IOException {
        // Stream content directly to S3 using a multipart upload
        var key = UUID.randomUUID() + extensionOf(metadata.originalFilename());
        s3Client.putObject(bucket, key, content, objectMetadata);
        return ProcessedFile.of(metadata, objectMetadata.getContentLength(),
                new S3Reference(bucket, key));
    }

    @Override
    public void removeFile(ProcessedFile file) {
        if (file.reference() instanceof S3Reference ref) {
            s3Client.deleteObject(ref.bucket(), ref.key());
        }
    }
}
```

---

## File Filtering

The `fileFilter` is a `Predicate<PartMetadata>` evaluated **before** any bytes are written. Rejected files are streamed past without touching the storage engine (no I/O performed, no disk space consumed).

```java
// Accept only images
.fileFilter(md -> md.contentType() != null && md.contentType().startsWith("image/"))

// Accept PDF and Word documents
.fileFilter(md -> Set.of("application/pdf",
        "application/msword",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        .contains(md.contentType()))

// Reject files with no content type
.fileFilter(md -> md.contentType() != null)
```

---

## Limits & Security

### Directory traversal prevention

`DiskStorageEngine` applies two independent defenses:

1. **Sanitization** — the client filename is stripped to its last path segment, and control characters are removed.
2. **Boundary check** — the resolved target path is `normalize()`d and verified to start with the destination directory; any path that escapes is rejected.

### Denial-of-Service prevention

`BoundedInputStream` throws `SizeLimitExceededException` the instant a configured limit is crossed — before any further bytes reach the storage engine. Combined with `maxFiles`, `maxFields`, `maxParts`, `fieldSizeLimit`, and `maxHeaderSize`, every major DoS vector is bounded.

---

## Transactional Cleanup

If any exception propagates out of `JMulter.parse()` (limit breach, I/O failure, malformed input), **all files persisted so far in that request** are passed to `StorageEngine.removeFile()` before the exception is re-thrown. This prevents orphaned files accumulating on disk:

```
File A stored ✓
File B stored ✓
File C → SizeLimitExceededException ✗
                  ↓ rollback
removeFile(A) ✓
removeFile(B) ✓
Exception re-thrown to caller
```

The caller always receives either a complete `JMulterResult` or an exception with a clean filesystem.

---

## Exception Hierarchy

```
JMulterException  (extends RuntimeException)
├── SizeLimitExceededException   — carries field, limit, observed
└── FileCountLimitExceededException — carries limit
```

All exceptions are unchecked so they can propagate naturally through servlet/reactive pipelines.

---

## Integrating with Frameworks

### Jakarta Servlet

```java
@WebServlet("/upload")
public class UploadServlet extends HttpServlet {
    private final JMulter jMulter = JMulter.builder()
            .storageEngine(new DiskStorageEngine(Path.of("/var/uploads")))
            .limits(JMulterLimits.builder().fileSizeLimit(10_000_000L).build())
            .build();

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp)
            throws IOException {
        var ct = req.getContentType();
        var boundary = ct.substring(ct.indexOf("boundary=") + 9);
        try {
            var result = jMulter.parse(req.getInputStream(), boundary);
            resp.getWriter().println("Uploaded " + result.files().size() + " file(s)");
        } catch (SizeLimitExceededException e) {
            resp.sendError(413, e.getMessage());
        }
    }
}
```

### Spring MVC / Spring Boot

```java
@RestController
public class UploadController {
    private final JMulter jMulter = /* configured instance */;

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<String> upload(HttpServletRequest request) throws IOException {
        var boundary = extractBoundary(request.getContentType());
        var result   = jMulter.parse(request.getInputStream(), boundary);
        return ResponseEntity.ok("Received " + result.files().size() + " file(s)");
    }
}
```

---

## Project Structure

```
jmulter/
├── pom.xml
├── .gitignore
├── README.md
├── lib/
│   └── junit-platform-console-standalone.jar   (test runner, not shipped)
└── src/
    ├── main/java/io/jmulter/
    │   ├── core/
    │   │   ├── JMulter.java                     ← Facade + Builder
    │   │   └── JMulterResult.java               ← Immutable result record
    │   ├── config/
    │   │   └── JMulterLimits.java               ← Limits record + Builder
    │   ├── parser/
    │   │   ├── MultipartParser.java             ← Routing, limits, filter
    │   │   ├── MultipartStream.java             ← Low-level boundary scanner
    │   │   └── PartHandler.java                 ← Callback contract (SRP)
    │   ├── io/
    │   │   └── BoundedInputStream.java          ← Size-limit enforcer
    │   ├── storage/
    │   │   ├── StorageEngine.java               ← Strategy interface
    │   │   ├── MemoryStorageEngine.java
    │   │   └── DiskStorageEngine.java
    │   ├── model/
    │   │   ├── ProcessedFile.java               ← Immutable file record
    │   │   ├── PartMetadata.java                ← Immutable header record
    │   │   └── StoredReference.java             ← Sealed: Memory | Disk
    │   ├── exception/
    │   │   ├── JMulterException.java
    │   │   ├── SizeLimitExceededException.java
    │   │   └── FileCountLimitExceededException.java
    │   └── example/
    │       └── JMulterExampleApplication.java
    └── test/java/io/jmulter/
        ├── storage/
        │   ├── MemoryStorageEngineTest.java      (18 tests)
        │   └── DiskStorageEngineTest.java        (11 tests)
        ├── io/
        │   └── BoundedInputStreamTest.java       (9 tests)
        ├── config/
        │   └── JMulterLimitsTest.java            (7 tests)
        ├── parser/
        │   └── MultipartParserTest.java          (22 tests)
        ├── core/
        │   └── JMulterTest.java                  (17 tests)
        └── integration/
            └── JMulterIntegrationTest.java       (25 tests)
```

---

## Building and Testing

**Requirements:** Java 17 or newer.

### Compile

```bash
# Gather sources
find src/main/java -name '*.java' > /tmp/main.txt

# Compile
javac -d out/main @/tmp/main.txt
```

### Run tests

```bash
# Download the JUnit standalone runner (one-time)
curl -o lib/junit-platform-console-standalone.jar \
  https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.10.2/junit-platform-console-standalone-1.10.2.jar

# Compile tests
find src/test/java -name '*.java' > /tmp/test.txt
javac -cp out/main:lib/junit-platform-console-standalone.jar -d out/test @/tmp/test.txt

# Run
java -jar lib/junit-platform-console-standalone.jar execute \
  -cp out/main:out/test --scan-classpath
```

### Run the example application

```bash
java -cp out/main io.jmulter.example.JMulterExampleApplication
```

### With Maven (if available)

```bash
mvn test
mvn exec:java -Dexec.mainClass=io.jmulter.example.JMulterExampleApplication
```

---

