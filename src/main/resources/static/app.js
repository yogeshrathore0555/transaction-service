const TX_API = "http://localhost:8081";
const WIREMOCK_ADMIN = "http://localhost:8089/__admin/mappings";

const STUB_IDS = {
    fraud: "99999999-9999-9999-9999-999999999991",
    sms: "99999999-9999-9999-9999-999999999992",
    cbs: "99999999-9999-9999-9999-999999999993"
};

let faults = { cbs: false, fraud: false, payment: false, account: false, sms: false };

function setMsg(txt) {
    document.getElementById("status-msg").textContent = txt;
}

async function sendTransfer(amount) {
    setMsg("Initiating ₹" + amount.toLocaleString() + " transfer...");
    try {
        const res = await fetch(TX_API + "/transfer/initiate", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ fromAccount: "ACC-1001", toAccount: "ACC-2002", amount: amount })
        });
        const data = await res.json();
        setMsg("Completed " + data.transactionId + " (" + data.correlationId + ") → Status: " + data.status + " | TraceID: " + data.traceId);
        await refreshAll();
        if (data.transactionId) {
            await loadJourney(data.transactionId);
        }
    } catch (e) {
        setMsg("Error calling Transaction Service (8081): " + e.message);
    }
}

async function sendBurst() {
    for (let i = 0; i < 5; i++) {
        await sendTransfer(2500 + i * 1000);
    }
}

// 1. Core Banking (E1) Failure via WireMock
async function toggleCbsFailure() {
    faults.cbs = !faults.cbs;
    try {
        if (faults.cbs) {
            await fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.cbs, { method: "DELETE" }).catch(() => {});
            await fetch(WIREMOCK_ADMIN, {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    id: STUB_IDS.cbs,
                    priority: 1,
                    request: { method: "POST", url: "/cbs/post" },
                    response: { status: 503, jsonBody: { error: "Core Banking (E1) Ledger Unavailable" } }
                })
            });
            setMsg("Injected Core Banking (E1) 503 Error in WireMock.");
        } else {
            await fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.cbs, { method: "DELETE" });
            setMsg("Restored Core Banking (E1).");
        }
    } catch (e) {
        setMsg("WireMock error (is 8089 running?): " + e.message);
    }
    updateFaultUI();
}

// 2. Fraud Engine (E2) 6s Timeout via WireMock
async function toggleFraudTimeout() {
    faults.fraud = !faults.fraud;
    try {
        if (faults.fraud) {
            await fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.fraud, { method: "DELETE" }).catch(() => {});
            await fetch(WIREMOCK_ADMIN, {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    id: STUB_IDS.fraud,
                    priority: 1,
                    request: { method: "POST", url: "/fraud/check" },
                    response: { status: 504, fixedDelayMilliseconds: 6000 }
                })
            });
            setMsg("Injected 6s Fraud API Timeout in WireMock.");
        } else {
            await fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.fraud, { method: "DELETE" });
            setMsg("Removed Fraud API Timeout.");
        }
    } catch (e) {
        setMsg("WireMock error (is 8089 running?): " + e.message);
    }
    updateFaultUI();
}

// 3. SMS Gateway (E3) 502 Failure via WireMock (Non-blocking -> Transfer still succeeds!)
async function toggleSmsFailure() {
    faults.sms = !faults.sms;
    try {
        if (faults.sms) {
            await fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.sms, { method: "DELETE" }).catch(() => {});
            await fetch(WIREMOCK_ADMIN, {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    id: STUB_IDS.sms,
                    priority: 1,
                    request: { method: "POST", url: "/gateway/notify" },
                    response: { status: 502, jsonBody: { error: "SMS Gateway Down" } }
                })
            });
            setMsg("Injected SMS/Email Gateway 502 Failure (Non-blocking).");
        } else {
            await fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.sms, { method: "DELETE" });
            setMsg("Restored SMS/Email Gateway.");
        }
    } catch (e) {
        setMsg("WireMock error (is 8089 running?): " + e.message);
    }
    updateFaultUI();
}

// 4. Microservice Fault Toggle (Account 8082 / Payment 8083)
async function toggleServiceFault(svc, port) {
    faults[svc] = !faults[svc];
    try {
        const res = await fetch("http://localhost:" + port + "/" + svc + "/fault?enabled=" + faults[svc], { method: "POST" });
        if (!res.ok) throw new Error("HTTP " + res.status);
        setMsg("Toggled " + svc + "-service fault to: " + faults[svc]);
    } catch (e) {
        faults[svc] = !faults[svc];
        setMsg("Failed to reach " + svc + "-service on port " + port + ": " + e.message);
    }
    updateFaultUI();
}

// 5. Unconditional Reset -> Guarantees 100% End-to-End Success on next run
async function resetAllFaults() {
    setMsg("Resetting all faults across WireMock and Microservices...");
    await Promise.allSettled([
        fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.cbs, { method: "DELETE" }),
        fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.fraud, { method: "DELETE" }),
        fetch(WIREMOCK_ADMIN + "/" + STUB_IDS.sms, { method: "DELETE" }),
        fetch("http://localhost:8082/account/fault?enabled=false", { method: "POST" }),
        fetch("http://localhost:8083/payment/fault?enabled=false", { method: "POST" })
    ]);

    faults = { cbs: false, fraud: false, payment: false, account: false, sms: false };
    updateFaultUI();
    setMsg("All simulated faults cleared. Click 'Initiate ₹15,000 Transfer' for a 100% end-to-end SUCCESS.");
}

function updateFaultUI() {
    document.getElementById("btn-cbs")?.classList.toggle("active", faults.cbs);
    document.getElementById("btn-fraud")?.classList.toggle("active", faults.fraud);
    document.getElementById("btn-payment")?.classList.toggle("active", faults.payment);
    document.getElementById("btn-account")?.classList.toggle("active", faults.account);
    document.getElementById("btn-sms")?.classList.toggle("active", faults.sms);

    document.getElementById("node-cbs")?.classList.toggle("faulted", faults.cbs);
    document.getElementById("node-fraud")?.classList.toggle("faulted", faults.fraud);
    document.getElementById("node-pay")?.classList.toggle("faulted", faults.payment);
    document.getElementById("node-acc")?.classList.toggle("faulted", faults.account);
    document.getElementById("node-sms")?.classList.toggle("faulted", faults.sms);

    document.getElementById("h-cbs").textContent = faults.cbs ? "DOWN (503)" : "HEALTHY";
    document.getElementById("h-cbs").className = faults.cbs ? "badge badge-down" : "badge badge-up";

    document.getElementById("h-fraud").textContent = faults.fraud ? "DEGRADED (TIMEOUT)" : "HEALTHY";
    document.getElementById("h-fraud").className = faults.fraud ? "badge badge-down" : "badge badge-up";

    document.getElementById("h-sms").textContent = faults.sms ? "DOWN (502)" : "HEALTHY";
    document.getElementById("h-sms").className = faults.sms ? "badge badge-warn" : "badge badge-up";
}

async function checkPort(port) {
    const el = document.getElementById("h-" + port);
    try {
        const r = await fetch("http://localhost:" + port + "/actuator/health");
        if (r.ok) {
            el.textContent = "UP";
            el.className = "badge badge-up";
            return;
        }
    } catch (_) {}
    el.textContent = "DOWN";
    el.className = "badge badge-down";
}

async function loadJourney(txId) {
    const res = await fetch(TX_API + "/api/transactions/" + txId);
    const data = await res.json();
    const tx = data.transaction;
    const container = document.getElementById("journey-detail");

    container.innerHTML = "";

    const summaryDiv = document.createElement("div");
    summaryDiv.style.marginBottom = "12px";
    summaryDiv.style.color = "#fff";
    summaryDiv.textContent = tx.transaction_id + " | Corr: " + tx.correlation_id + " | Amount: ₹" + Number(tx.amount).toLocaleString() + (tx.failure_reason ? " | Root Cause: " + tx.failure_reason : "");
    container.appendChild(summaryDiv);

    data.steps.forEach(function(s) {
        const card = document.createElement("div");
        card.className = "step-card " + s.result;

        const left = document.createElement("div");
        const title = document.createElement("strong");
        title.textContent = "Step " + s.step_number + ": " + s.service_name;
        const sub = document.createElement("div");
        sub.style.fontSize = "0.78rem";
        sub.style.color = "#9ca3af";
        sub.textContent = s.operation + (s.error_detail ? " — " + s.error_detail : "");
        left.appendChild(title);
        left.appendChild(sub);

        const right = document.createElement("div");
        right.style.textAlign = "right";
        const badge = document.createElement("span");
        badge.className = "badge " + (s.result === "SUCCESS" ? "badge-up" : (s.result === "NOT_EXECUTED" ? "badge-warn" : "badge-down"));
        badge.textContent = s.result;
        const timing = document.createElement("div");
        timing.style.fontSize = "0.75rem";
        timing.style.color = "#9ca3af";
        timing.style.marginTop = "3px";
        timing.textContent = s.duration_ms + " ms" + (s.http_status ? " (HTTP " + s.http_status + ")" : "");
        right.appendChild(badge);
        right.appendChild(timing);

        card.appendChild(left);
        card.appendChild(right);
        container.appendChild(card);
    });
}

async function refreshAll() {
    [8081, 8082, 8083, 8084].forEach(checkPort);

    try {
        const sumRes = await fetch(TX_API + "/api/metrics/summary");
        const sum = await sumRes.json();
        const total = Number(sum.total_transactions || 0);
        const ok = Number(sum.successful_transactions || 0);
        const rate = total === 0 ? 100 : Math.round((ok / total) * 100);

        document.getElementById("kpi-total").textContent = total;
        document.getElementById("kpi-rate").textContent = rate + "%";
        document.getElementById("kpi-failed").textContent = sum.failed_transactions || 0;
        document.getElementById("kpi-settled").textContent = "₹" + Number(sum.settled_amount_inr || 0).toLocaleString();
        document.getElementById("kpi-impact").textContent = "₹" + Number(sum.failed_amount_inr || 0).toLocaleString();

        const listRes = await fetch(TX_API + "/api/transactions");
        const txs = await listRes.json();
        const tbody = document.getElementById("tx-table");
        tbody.innerHTML = "";

        txs.forEach(function(t) {
            const tr = document.createElement("tr");
            tr.onclick = function() { loadJourney(t.transaction_id); };

            const tdId = document.createElement("td");
            tdId.textContent = t.transaction_id;
            tdId.style.fontWeight = "bold";

            const tdCorr = document.createElement("td");
            tdCorr.textContent = t.correlation_id;

            const tdAmt = document.createElement("td");
            tdAmt.textContent = "₹" + Number(t.amount).toLocaleString();

            const tdStatus = document.createElement("td");
            const badge = document.createElement("span");
            badge.className = "badge " + (t.status === "SUCCESS" ? "badge-up" : (t.status === "BUSINESS_REJECTED" ? "badge-warn" : "badge-down"));
            badge.textContent = t.status;
            tdStatus.appendChild(badge);

            const tdAlert = document.createElement("td");
            tdAlert.textContent = t.notification_status || "-";

            tr.appendChild(tdId);
            tr.appendChild(tdCorr);
            tr.appendChild(tdAmt);
            tr.appendChild(tdStatus);
            tr.appendChild(tdAlert);
            tbody.appendChild(tr);
        });
    } catch (e) {
        console.error("Refresh error:", e);
    }
}

window.addEventListener("DOMContentLoaded", function() {
    refreshAll();
    setInterval(refreshAll, 5000);
});



