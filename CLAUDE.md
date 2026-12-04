# CLAUDE.md

## Rules

1. Always use ASD-STE100 Simplified Technical English. This applies to all text: answers in the CLI and text in files (comments, documentation, commit messages).
2. Do not add JavaDoc comments unless the user asks for them explicitly. Exception: a JavaDoc comment on a class is permitted. Keep it concise, and write about the responsibilities of the class. If you add other information that is not about the responsibilities, start it with "Note:".
3. Implement each feature and each fix in its own git branch. Do not work directly on `main`.
4. To make a git commit, always use the `/git-commit` skill. Do not run `git commit` directly. Make a commit only when the user asks for it.
5. Do not add references to Claude in commits or pull requests. For example, do not add a "Co-Authored-By: Claude" line to commit messages, and do not add a "Generated with Claude Code" line to PR descriptions. Reason: the human author is responsible for the code, not Claude.

## Tests

1. In tests, use AssertJ (`org.assertj.core.api.Assertions`) for all assertions. Use static imports, for example `assertThat`, `catchThrowable` and `fail`. Do not use JUnit assertions (`org.junit.jupiter.api.Assertions`), Hamcrest, the Java `assert` statement, or `throw new AssertionError(...)`. Mockito `verify` is permitted to examine interactions. For assumptions, use AssertJ `assumeThat` (`org.assertj.core.api.Assumptions`), not JUnit `assumeTrue` or `assumeFalse`.
2. Each new feature and each fix must have test(s). These items do not need tests:
   * CI workflows (`.github/workflows/`)
   * Scripts (`scripts/`)
3. Each constructor that exists only for tests must have this line comment directly above it: `// Test-only constructor. Do not call it from production code.` A test-only constructor must not be `public`. Use package-private access.

## Development

- The Makefile controls the tests.
- To run the full test suite, use `make test`.
