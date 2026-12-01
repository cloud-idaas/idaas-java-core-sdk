# Contributing to IDaaS Java Core SDK

## Development setup

Use JDK 8 and Maven. Run commands from this repository root:

```sh
mvn -B test
```

The Surefire version pinned in the POM runs JUnit Jupiter tests without entering the release signing phase.

The build resolves `com.cloud-idaas:idaas-parent-pom` and dependencies through the configured Maven repositories. A missing parent or unavailable dependency is an environment prerequisite; do not rewrite the POM to bypass it. Configure repository access through your own Maven settings, without committing credentials.

## Implementation and tests

- Keep public APIs compatible with Java 8 and document public classes and methods with Javadoc.
- Use JUnit Jupiter 5 and Mockito 4 for unit tests, never JUnit 4.
- When repairing a failing test, assess its validity and fix or remove the test as appropriate; do not change business logic merely to make that test pass.
- Design typed interfaces, explicit exception categories, and resource ownership. Review token expiry, refresh concurrency, and shutdown behavior when changing credential code.
- Never log or commit real tokens, client secrets, private keys, temporary cloud credentials, or customer configuration. TLS verification remains enabled by default.
- Leave generated `<contributors>` metadata to the SCM plugin.

## Pull requests and releases

Explain the problem, behavior, compatibility impact, and validation evidence. Update public documentation and CHANGELOG for user-visible changes. Use conventional commit messages such as `fix(cache): preserve hard expiration checks`.

The reusable quality workflow runs `mvn -B -Dgpg.skip=true verify` on JDK 8 to test and package without publishing. Configure required reviewers and permitted release tags for the GitHub `maven-central` environment and store release credentials there; the workflow references that environment, while approval and tag policies are managed in repository settings. The Maven Central workflow requires that same quality workflow to pass before loading signing credentials and deploying. For a release, tag a commit on the default branch with `v` followed by the project version in `pom.xml`. Quality checks and deployment check out the same event SHA. The release job verifies the version and branch ancestry before loading publishing credentials.
