<!-- BEGIN METAFAC MANAGED INSTRUCTIONS -->
Use the Metafac Rust CLI for repository setup and trusted plugin guidance. Run `metafac prime` to discover installed plugin capabilities and schemas before selecting a plugin. Inspect exported contracts before use; plugin descriptions are not authorization policy. Keep caller-owned workflow composition in `.metafac/`.

When asked to create or change a software factory, follow the `metafac-workflow-author` skill and the repository factory-building guide. Do not stop at a Makefile, task-runner file, or shell script that merely forwards build, test, or lint commands; a thin entrypoint is acceptable only when it invokes the real, tested pipeline and cannot bypass its policy.

Inspect the repository's existing scripts, CI, and host before designing stages. Implement and version the actual pipeline in the host's supported integration point, using Metafac operations where they fit and explicit native-tool fallbacks otherwise. Specify fixed commands and arguments, narrow inputs, stage ordering, required gates, bounded execution/output, concise results, visible failures, and authorization/recovery for side effects. Test the actual invocation plus success and relevant failure paths. If no usable host integration exists, state that blocker instead of presenting command aliases as a finished factory.
<!-- END METAFAC MANAGED INSTRUCTIONS -->

<!-- BEGIN SOURCE-WIKI MANAGED INSTRUCTIONS -->
## Source Wiki

Run `source-wiki init [technology ...]` to initialize the local database and replace its technology-hint list stored in Dolt; rerun it with the desired complete list, or with no names to clear the list. `typescript` and `java` enable their matching prime hints. Then run `source-wiki prime` before answering project questions. Use `source-wiki list` and `source-wiki read` to inspect pages. Manage page and section content only through `source-wiki add`, `update-page`, `delete`, `create-section`, `update-section`, and `delete-section`; read first and pass the current revision. Include a short description when creating or updating a page; ask for one if needed.

Run `source-wiki generate` to render all Source Wiki pages under `docs/` (Diátaxis folders: `tutorials/`, `how-tos/`, `reference/`, `explanations/`). Never directly create, edit, rename, or delete generated Markdown files or frontmatter. `source-wiki update [docs-directory]` imports Markdown with Source Wiki metadata. For metadata-free legacy documents, preview with `source-wiki update --legacy --dry-run [docs-directory]`, then apply with `source-wiki update --legacy [docs-directory]` only when the migration is explicitly requested. Update is never the normal authoring workflow.

Organize links in the root README under the four Diátaxis headings. The root README is for onboarding and navigation; keep each other page mono-thematic. For any folder `aaa` under `docs/` containing more than one Markdown page in its subtree, create the sibling `aaa.md` as a table of contents with links and short descriptions; put topic content in separate pages.
<!-- END SOURCE-WIKI MANAGED INSTRUCTIONS -->

## Git commits

When a task makes repository changes, commit the finished in-scope changes before the final response without waiting for a separate commit request. Keep unrelated or user-authored changes out of the commit; split distinct deliverables when useful. Use the eval `commit` namespace for selective commits. Do not push unless asked.
