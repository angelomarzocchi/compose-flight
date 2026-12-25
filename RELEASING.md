# Releasing

1. Write the version in `gradle.properties`, in the README's install snippet and in `CHANGELOG.md`.
2. If the public API changed, `./gradlew :flight:apiDump` and read the diff of `flight/api/flight.api`:
   a line taken away is a major version, a line added a minor one.
3. Commit, wait for a green CI on `main`, then tag that commit with the version and push the tag.

The tag does two things. JitPack builds it the first time someone asks for it. The
[Release workflow](.github/workflows/release.yml) signs it and uploads it to the
[Central Portal](https://central.sonatype.com/publishing/deployments), where it waits: check it there and
press **Publish**. It cannot be taken back afterwards. Its coordinates are
`io.github.angelomarzocchi:flight:<version>`.

## Once, before the first release on Maven Central

- Sign in to [central.sonatype.com](https://central.sonatype.com) with the GitHub account
  `angelomarzocchi`: the namespace `io.github.angelomarzocchi` comes verified with it.
- Make a user token there (Account → Generate User Token).
- Make a signing key and send its public half to a key server:

  ```
  gpg --full-generate-key
  gpg --keyserver keyserver.ubuntu.com --send-keys <key id>
  gpg --armor --export-secret-keys <key id>
  ```

- In the repository, Settings → Secrets and variables → Actions:

  | Secret | What |
  |---|---|
  | `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` | the two halves of the user token |
  | `SIGNING_KEY` | the last command's output, whole |
  | `SIGNING_KEY_PASSWORD` | the key's passphrase |

Without them the Release workflow fails on its first step and nothing else changes: JitPack does not
need it.
