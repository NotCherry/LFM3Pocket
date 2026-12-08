# ADR 0058 — Storage-linked models are read via open SAF descriptors

- Status: Accepted
- Date: 2026-12-08
- Related: [#397](https://github.com/NotCherry/LFM3Pocket/pull/397), [ADR 0056](0056-model-library-projector-pool-and-startup-default.md)

## Context

[ADR 0056](0056-model-library-projector-pool-and-startup-default.md) keeps a GGUF model or multimodal projector on device storage as a Storage Access Framework link ("Storage link") instead of copying it into the app's private files. The content resolver returns an already-open read descriptor for that document.

The first storage-link path treated `/proc/self/fd/N` as a normal filesystem path and re-opened it for GGUF preflight, for the native llama.cpp load, and for the projector load. Opening that path does not duplicate the descriptor. The kernel follows the symlink and runs a fresh `open`, with the app's permission checks. On Android 11 and later, scoped storage — FUSE providers and SELinux — denies that re-open with `EACCES`. `fstat`, positional reads, `dup`, and `mmap` on the descriptor the resolver already returned succeed.

The failure stayed hidden. Test documents lived in the app's own cache, where re-opening `/proc/self/fd/N` is allowed, and the exercised journey was the private import copy. A private import still streams the document into app files and then reads that ordinary file. A storage link has no such file. Once Storage link was the primary way to add a model, real device storage failed in Settings with permission denied.

## Decision

1. **The open descriptor is the storage link.** A storage-linked model is inspected, validated, and loaded through the descriptor the content resolver already returned. Those steps do not re-open `/proc/self/fd/N`. Size and bytes come from the open descriptor. A `/proc/self/fd/N` string may still name that descriptor. It is a label for the descriptor, and opening it by path is not how the file is read.

2. **One model-file source.** A private app copy and an opened storage link share one source (`ModelFileSource`) from GGUF preflight and metadata inspection through pair validation and load. Inspection, validation, and the llama.cpp weight load of a storage link all read that source's descriptor. The projector path in decision 5 is the only step that still needs a filesystem path.

3. **GGUF headers are positional reads.** Header and metadata inspection reads the descriptor at explicit offsets. The read does not open a path, and it does not depend on a shared file position, so one duplicate of the descriptor can inspect the header while another loads the weights.

4. **Native weight load uses a duplicated descriptor.** The llama.cpp model load, including the reload that falls back from GPU to CPU, reads a duplicate of the storage-link descriptor. Mapping the weights stays the default. When that descriptor cannot be mapped, the load continues without mapping. A private app copy, which has no content-resolver descriptor, still loads from its filesystem path. If a caller still passes a `/proc/self/fd/N` label, native load resolves that label back to the descriptor and duplicates it.

5. **Projectors may stage one temporary copy.** The upstream projector loader (`mtmd`) accepts a filesystem path and has no descriptor entry. When `/proc/self/fd/N` can be re-opened, the projector stays a zero-copy read of that path. When it cannot, Hanami streams the descriptor into one temporary file in the app's private cache and loads that file. This is a bounded exception to the zero-copy storage-link rule. A CPU load deletes the copy when load finishes. A GPU-offload session keeps the copy until unload or until the storage lease is released, because the GPU-to-CPU reload reads the projector from that path again. The copy is a cache artifact. The library entry stays the storage link, and the file on device storage stays where the user put it.

## Consequences

- **Benefit:** A storage link opens and loads on Android 11 and later, where re-opening the descriptor path is denied. The main weights stay a mapping of the open descriptor when the descriptor can be mapped. Preflight, validation, and load share one source, so they see the same bytes. The GPU-to-CPU reload uses that same descriptor.
- **Cost:** The projector exception spends temporary disk and a full extra read, up to the size of the projector. A CPU load holds that space only for the load. A GPU-offload session holds it until unload or lease release. A descriptor that cannot be mapped is read without mapping, which uses more memory and I/O than a mapping. That fallback stays inside the load. The model is not copied into the private library to avoid it.
- **Constraint:** New code that inspects or loads a storage-linked model or projector goes through the descriptor-based source. A new path-only consumer gains a descriptor entry, or it uses the same temporary cache copy and deletes that copy. It does not copy the weights into the saved library to obtain a path, and it does not re-open `/proc/self/fd/N` and treat a successful open as proof that device storage works.
- **Constraint:** Regression coverage for storage-link loading uses a descriptor whose path cannot be re-opened, in the unit tests, the native host test, and the instrumented end-to-end tests. A fixture in the app's own cache still allows the path re-open, which is how this failure stayed hidden.
