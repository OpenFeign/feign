# Feign Jakarta JaxRS 4

Feign Jakarta JaxRS 4 module is dedicated to testing the compatibility of the JaxRS 3 module with JaxRS 4 to ensure seamless integration with the latest version.

A separated module is required due java version requirement.

## Server-side scanning
Feign client interfaces carry the same `jakarta.ws.rs` annotations that JAX-RS servers look for. A server-side scanner, such
as Apache CXF with `cxf.jaxrs.component-scan=true`, can register a Feign client bean as a server resource and expose
it as an inbound endpoint that forwards calls to the target service. Disable component scanning or restrict it with
`cxf.jaxrs.component-scan-packages` / `cxf.jaxrs.classes-scan-packages`, and keep Feign client interfaces out of the
packages your server scans.
