# Changelog

All notable changes to this project will be documented in this file.

## [1.3.0] - unreleased

### Changed
- **Breaking:** requires Magnolia 6.4, Java 17 or newer and a Jakarta EE 10 servlet container (e.g. Tomcat 10.1). No longer runs on Magnolia 6.3 or Tomcat 9.
- Magnolia 6.4 support: migrated from `javax.*` to `jakarta.*` (inject, servlet, JAX-RS)
- module descriptor requires Magnolia core `6.4/*`
- built against Magnolia 6.4.12: Micrometer Prometheus registry 1.17.1, magnolia-license 3.0.0
- heap dump endpoint removes the dumps of earlier requests before it writes a new one
- heap dump endpoint answers with status 409 while another heap dump is being written
- test dependencies JUnit, Mockito and byte-buddy managed by the Magnolia BOM

## [1.1.1] - 2023-12-05

### Changed
- migrate the project to IBM open source GitHub

## [1.1.0] - 2023-01-11

### Changed
- Prometheus Micrometer implementation

[1.1.1]: https://github.com/IBM/magkit-monitoring/releases/tag/magkit-monitoring-1.1.1
[1.1.0]: https://github.com/IBM/magkit-monitoring/releases/tag/magkit-monitoring-1.1.0
