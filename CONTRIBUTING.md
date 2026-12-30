# Contributing to TinyEQ

Thanks for your interest! Bug reports, ideas and code are all welcome, in English or German.

## Reporting bugs

Open an [issue](https://github.com/David-Birk/tinyeq/issues) and include:

- your distribution and the output of `tinyeq --version` and `tinyeq status`
- the log: `journalctl --user -u tinyeq -n 50`
- for the app: Android version, app version and the steps that led to the problem

Please report security issues [privately](https://github.com/David-Birk/tinyeq/security/advisories/new), not as a public issue.

## Submitting code

1. Fork the repository and create a branch.
2. Make your change and run the tests:
   ```bash
   cargo test                                    # daemon
   cd android && gradle testDebugUnitTest        # app
   ```
3. Open a pull request and describe what changes for users.

This repository is a mirror of a private GitLab. Pull requests are therefore not merged here directly. They are applied
there and then appear here, with you as the commit author.

## Guidelines

- **Protect the speakers.** Nothing may suddenly get louder or pop, including on restarts, updates and unreadable files.
- **Never block the audio thread.** No waiting on locks, no allocations, no I/O.
- **Keep old settings readable.** If the format changes, add a test that loads an old file.
- **Keep app and daemon in sync.** The filter formulas live in `src/dsp.rs` and `Biquad.kt`.
- The user interface, code comments and detailed documentation are in German.

For an introduction to the code, see [Development](docs/entwicklung.md) (German).
By contributing, you agree that your work is released under the [MIT License](LICENSE).
