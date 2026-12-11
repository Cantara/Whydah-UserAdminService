# Agent Instructions

This repository's agent context lives in [`CLAUDE.md`](./CLAUDE.md) — read that file.
This `AGENTS.md` exists only because some non-Claude coding agents read `AGENTS.md`
instead of `CLAUDE.md`; there is no content here that differs from it.

This repository has a `knowledge.yaml` manifest at the root — read `kcp_version`
directly from that file rather than trusting a citation here. (A previous version of
this file cited "KCP v0.14" long after `knowledge.yaml`'s own `kcp_version` had moved
on to `0.21` and then `0.26`, because each manifest upgrade only touched
`knowledge.yaml` itself — see skill `uas-knowledge-yaml-drift`. Hardcoding the number
here would only recreate the same drift at the next bump.) It is signed with Ed25519.

Part of the [Cantara](https://wiki.cantara.no) open source ecosystem — federated KCP
knowledge graph. Org manifest: https://wiki.cantara.no/knowledge.yaml
