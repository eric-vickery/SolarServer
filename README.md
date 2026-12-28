# SolarServer

A Java service that bridges a home solar installation to MQTT. It polls two data sources, computes how much solar power is safely available for EV charging, and publishes everything to one or more MQTT brokers.

- **Schneider Conext Combox** (Modbus TCP) – inverter/charger, battery and PV data
- **Brultech Dashbox** (HTTP) – per-circuit power monitoring, including the EV charger
- **Solar analyzer** – derives `availableSolarPower`, the number of watts the EV charger can draw without discharging the house battery

> **Note:** This app is very specific to my own solar setup (a Schneider Combox, a Brultech Dashbox, and a particular EV charger and battery bank). It could easily be modified to support a different system by changing the register map in `Combox.json`, the circuit mapping in `BrultechDevice.java`, and the constants in `SolarAnalyzer.java`.

The MQTT data it publishes is consumed by the mobile app in [eric-vickery/solar-monitor](https://github.com/eric-vickery/solar-monitor).

## How it works

`SolarServer` starts independent timers and then blocks until shutdown:

| Timer | Default period | Job |
|-------|----------------|-----|
| Combox | 2000 ms | Reads Modbus registers defined in `src/main/resources/Combox.json` |
| Dashbox | 2000 ms | Fetches circuit wattages from `/index.php/pages/search/getWattVals` |
| Analyzer | 1500 ms | Pulls the latest values from the other providers and updates the available-solar figure |
| MQTT publisher (one per broker) | 5000 ms | Publishes every field from all providers, whether or not it changed |

### Analyzer behavior

The output is at most 7200 W (the EV charger maximum) and follows the battery: after each change it waits 10 s to settle, then steps up (at most 1000 W) or down (at most 1500 W) by about the amount needed to leave the battery charging at 125 W. Blocks and long discharges ramp down 500 W every 2 s. Safeguards:

- **Combox read failures** – a poll is applied only if every register was read, so MQTT keeps the last good values and `combox/lastPublishedTime` shows their age. After 20 s without a good read the output is held, and after 60 s it drops to 0.
- **Blocks** – output drops to 0 while the charger is not in Bulk/Absorb/Absorb Exit Pending/Float/Equalize (`BLOCKED_CHARGER_STATUS`) or the battery voltage is below the minimum (`BLOCKED_BATTERY_VOLTAGE_LOW`).
- **Voltage floor** – in every charging state except Float, no start or raise below 57.2 V. If the voltage stays below it for 20 s, step down 500 W every 10 s to 2000 W; if it is still low 3 minutes after the dip began, turn off. After stepping down, no raise until the voltage has been back up for 90 s (`LIMITED_BY_BATTERY_VOLTAGE`).
- **Finding the ceiling** – when a raise pulls the voltage under the floor, only about that much is taken back, and raises within 1000 W of that level are limited to 500 W, then 250 W. From the third failure the wait doubles each time, up to 10 minutes. This is forgotten after 20 minutes without a failure, or in Float.
- **Minimum output** – the output is either 0 or at least 2000 W, because the OpenEVSE needs about 6 A to start. It starts at 2000 W after a surplus has lasted 30 s, and after turning off stays off for 5 minutes (longer after repeated failed tries, below). Outside Bulk the surplus can't be measured, so starting is a probe.
- **Wait for the EV** – no raise until the EV has drawn within 750 W of the offer for 3 s.
- **Slow to raise again** – once equilibrium has been found, each raise needs a surplus lasting 30 s. Lowering is not delayed.
- **Short shortfalls** – at 2000 W the battery may run short for 60 s before the output turns off.
- **Equilibrium hold** – no change while the battery is charging between 50 W and 200 W (0–20 W in Float; the lower limit is 0 W when full).
- **Low-battery correction** – below that band, step down and let it settle.
- **Discharge delay** – discharge beyond −175 W is trimmed after 10 s; if it lasts 3 minutes, ramp to 0.
- **Failed tries** – a run under 30 minutes that ends on low battery power or voltage is a failed try. After one, the next start waits 5 minutes; after more, 30 minutes; and either way the surplus must last 5 minutes. A run of 30 minutes or more clears the count.
- **Giving up** – 3 failed tries in a row late in the day (from 2 hours before sunset) end it for the day, as do 8 starts in a day. Without `LATITUDE` and `LONGITUDE` it is never late, so only the start limit applies.
- **Full-charge rule** – once the battery has reached full charge, a drop in SOC below 97.8% gives up for the day.
- **Midnight reset** – all state is cleared at midnight.

Tuning constants live at the top of `SolarAnalyzer.java`.

## MQTT topics

Topics are retained. Combox topics are defined per register in `Combox.json` (e.g. `combox/lastPublishedTime`).

- `combox/…` – Combox registers
- `dashbox/…` – circuit power (`main`, `evCharger`, `wellPump`, `dryer`, …) and `solarRoomTempF` / `solarRoomTempC`
- `solarAnalyzer/availableSolarPower`, `inDischargeDelay`, `waitingToRetry`, `failedTries` (in a row), `houseBatteryHitFullCharge`, `givenUpForDay`
- `solarAnalyzer/state` – one of `RAMPING_UP`, `RAMPING_DOWN`, `AT_MAXIMUM`, `HOLDING`, `WAITING_FOR_SURPLUS`, `WAITING_FOR_EV`, `LIMITED_BY_BATTERY_VOLTAGE`, `CONFIRMING_SURPLUS`, `RESTART_DELAY`, `STALE_COMBOX_DATA`, `NO_COMBOX_DATA`, `BLOCKED_CHARGER_STATUS`, `BLOCKED_BATTERY_VOLTAGE_LOW`, `DISCHARGE_DELAY`, `GIVEN_UP_SOC`, `GIVEN_UP_RETRIES`, `GIVEN_UP_MAX_STARTS`
- `solarAnalyzer/stateDetail` – the reason for the state, with the numbers
- `solarAnalyzer/lastZeroReason` – when and why the output last dropped to 0 (`none` after a restart or the daily reset)

## Configuration

All configuration is via environment variables, kept in `SolarServer.env`. That file contains sensitive information (broker credentials) and is git-ignored, so never commit it.

| Variable | Default | Description |
|----------|---------|-------------|
| `COMBOX_ADDRESS` | required | Combox IP address |
| `TZ` | `America/Denver` in `docker-compose.yml` | Time zone that sets when the midnight reset happens |
| `LATITUDE` / `LONGITUDE` | – | Site location in decimal degrees, north and east positive (west is negative). Used to calculate sunset |
| `COMBOX_PORT` | `502` | Modbus TCP port |
| `DASHBOX_HOST` | required | Dashbox hostname |
| `COMBOX_POLLING_FREQ` | `2000` | Combox poll interval (ms) |
| `DASHBOX_POLLING_FREQ` | `2000` | Dashbox poll interval (ms) |
| `ANALYZER_CALCULATION_FREQ` | `1500` | Analyzer interval (ms) |
| `MQTT_CONSOLE_MODE` | `false` | Print payloads to stdout instead of connecting to a broker |
| `MQTT_BROKER` | – | Primary broker URL, e.g. `tcp://host:1883` or `ssl://host:8883` |
| `MQTT_BROKER_NAME` | – | Label used in logs |
| `MQTT_USERNAME` / `MQTT_PASSWORD` | – | Optional credentials |
| `MQTT_PUBLISHING_FREQ` | `5000` | Publish interval (ms) |

### Additional brokers

Add more brokers by suffixing the MQTT variables with `_2`, `_3`, … (`MQTT_BROKER_2`, `MQTT_BROKER_NAME_2`, `MQTT_USERNAME_2`, `MQTT_PASSWORD_2`, `MQTT_PUBLISHING_FREQ_2`). Each broker publishes on its own timer. Numbering must be contiguous; the first missing `MQTT_BROKER_N` ends the search. If `MQTT_PUBLISHING_FREQ_N` is omitted it falls back to `MQTT_PUBLISHING_FREQ`.

## Building and running

Requires JDK 24 and Maven.

`EasyModbusJavaClient.jar` is not on Maven Central, so install it from `lib/` once:

```bash
mvn install:install-file -Dfile=lib/EasyModbusJavaClient.jar -DgroupId=de.re.easymodbus -DartifactId=EasyModbus -Dversion=2.8.0 -Dpackaging=jar
```

Then build a shaded jar and run it:

```bash
mvn package
```

```bash
set -a; source SolarServer.env; set +a; java -jar target/SolarServer.jar
```

Set `MQTT_CONSOLE_MODE=true` to try it without a broker.

The version is set by `<version>` in `pom.xml` and is logged at startup.

## Docker

The `Dockerfile` does a multi-stage build (Maven + Temurin 24) and runs on `eclipse-temurin:24-jre`. `docker-compose.yml` builds for `linux/amd64` and `linux/arm64`, reads `SolarServer.env`, and uses host networking so the container can reach the Combox on the local network.

```bash
docker compose up -d --build
```

## License

Released under the [MIT License](LICENSE).

## Project layout

```
src/main/java/com/fiedlervickery/
├── SolarServer.java      entry point, timers, shutdown hook
├── combox/               Modbus client and register definitions
├── brultech/             Dashbox HTTP client
├── analyzer/             SolarAnalyzer – available-solar logic, SunsetCalculator
└── mqtt/                 publishers (broker / console), fields and payloads
src/main/resources/Combox.json   register map and MQTT topics
```
