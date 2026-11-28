# XSD Simulator

Spring Boot 4.1.1 + Kotlin, Java 21, no Spring Security, no database.
Reads any supported XSD at runtime, generates XML, validates it, writes it to a folder.

## Run
    ./gradlew bootRun

External folders (absolute paths allowed):

    SIM_XSD_DIR=/opt/sim/xsd SIM_INPUT_DIR=/opt/sim/input SIM_OUTPUT_DIR=/opt/sim/output ./gradlew bootRun

On Windows PowerShell, set `$env:SIM_XSD_DIR="C:\sim\xsd"` (and the others) first, then `.\gradlew.bat bootRun`.

| Folder | Content |
|---|---|
| xsd | `<name>.xsd`, plus any files it includes or imports (all inside this folder) |
| input | optional `<name>.properties` with value rules |
| output | generated files, in `output/<name>/` |

## API

    curl http://127.0.0.1:8080/api/schemas
    curl http://127.0.0.1:8080/api/schemas/machine/preview
    curl -X POST http://127.0.0.1:8080/api/simulations -H "Content-Type: application/json" -d '{"schema":"machine","intervalMs":1000,"maxMessages":10}'
    curl http://127.0.0.1:8080/api/simulations
    curl -X DELETE http://127.0.0.1:8080/api/simulations/<id>

## Value rules

    _root=ElementName                     choose the root if the XSD has several
    Machine/Temperature=range:60.0..90.0
    Machine/@id=fixed:MC-0001
    State=oneof:RUNNING|IDLE              a bare name matches anywhere
    Machine/@seq=sequence:1
    Machine/Alarm#count=2                 repeats, kept within minOccurs/maxOccurs

Without rules: the first root element is used, optional parts appear once, values come from XSD types and limits.
Changes to XSDs or rules apply to the next preview or start.

## Limits
Every message is validated; invalid XML is never written (see `lastError` or the API error).
Not supported or only partly: required `xs:any`, `redefine`/`override`, XSD 1.1, `key`/`keyref`/`unique`,
complex regex patterns (use a rule), unions (first member only), QName values, URL schema locations.
Rules are random per message: there is no machine behaviour over time yet.

No authentication, so the server listens on 127.0.0.1 only. Add protection before exposing it.
