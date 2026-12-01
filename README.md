# EventReplay

An event-driven failure reproduction framework under development. ER-001
establishes the Java project and core event representation. Scenario parsing,
delivery, invariant checking and sequence reduction are not implemented.

## Development

Use OpenJDK 21 and Maven 3.9 or later on native Fedora. Check the active tools:

```bash
java -version
javac -version
mvn --version
```

If several JDKs are installed, set `JAVA_HOME` to your JDK 21 installation and put
`$JAVA_HOME/bin` first on `PATH`. Maven's version output should show Java 21.
The POM compiles with `--release 21` and runs JUnit 5 tests through Surefire.

```bash
mvn test
mvn clean verify
```

Production code belongs in `src/main/java`; tests belong in `src/test/java`.
There are no runtime dependencies or external services in this increment.
