import http from "k6/http";
import { check } from "k6";

const rate = Number(__ENV.RATE || 1000);
const seconds = rate === 2000 ? 3 : 10;
if (![1000, 2000].includes(rate)) throw new Error("Unsupported load profile");

export const options = {
  // Only the isolated loopback instance uses this ephemeral local certificate.
  insecureSkipTLSVerify: true,
  scenarios: {
    reads: {
      executor: "constant-arrival-rate", rate, duration: seconds + "s",
      timeUnit: "1s", preAllocatedVUs: 128, maxVUs: 400,
    },
  },
  thresholds: {
    http_req_duration: ["p(95)<300"],
    http_req_failed: ["rate<0.001"],
    checks: ["rate==1"],
    http_reqs: ["count>=" + (rate * seconds)],
    dropped_iterations: ["count==0"],
  },
};

export default function () {
  const res = http.get("https://127.0.0.1:9443/api/v1/feed", { redirects: 0 });
  check(res, {
    "both 20-item lists served": r =>
      r.status === 200 && r.json("notices.items").length === 20 &&
      r.json("lectures.items").length === 20,
  });
}
