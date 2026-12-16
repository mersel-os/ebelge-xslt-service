import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { test } from "node:test";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../", import.meta.url));
const appKey = "XSLT_ADMIN_PASSWORD";
const grafanaKey = "GF_SECURITY_ADMIN_PASSWORD";

// Ignore developer secrets and never print the resolved configuration.
function render(file, values) {
  const env = { ...process.env };
  delete env[appKey];
  delete env[grafanaKey];
  return spawnSync("docker", [
    "compose", "--env-file", "/dev/null", "-f", file, "config", "--format", "json",
  ], { cwd: root, encoding: "utf8", env: { ...env, ...values } });
}

for (const file of ["docker-compose.yml", "monitoring/docker-compose.yml"]) {
  const monitoring = file.startsWith("monitoring/");
  const keys = monitoring ? [appKey, grafanaKey] : [appKey];
  const secrets = () => Object.fromEntries(keys.map(key => [key, randomBytes(24).toString("hex")]));

  for (const key of keys) {
    test(`${file} requires non-empty ${key}`, () => {
      const values = secrets();
      delete values[key];
      for (const input of [values, { ...values, [key]: "" }]) {
        const result = render(file, input);
        assert.notEqual(result.status, 0);
        assert.ok(result.stderr.includes(key), "Expected a missing variable error");
      }
    });
  }

  test(`${file} forwards independent secrets for each deployment`, () => {
    for (const values of [secrets(), secrets()]) {
      const result = render(file, values);
      assert.equal(result.status, 0);
      const { services } = JSON.parse(result.stdout);
      const app = services["xslt-service"].environment;
      assert.equal(app.SPRING_PROFILES_ACTIVE, "prod");
      assert.ok(app[appKey] === values[appKey]);
      assert.ok(!(grafanaKey in app));
      if (monitoring) {
        const grafana = services.grafana.environment;
        assert.ok(grafana[grafanaKey] === values[grafanaKey]);
        assert.ok(!(appKey in grafana));
      }
    }
  });
}
