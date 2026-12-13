const shell = document.getElementById("shell");
const toast = document.getElementById("toast");

const goSignup = document.getElementById("goSignup");
const goSignin = document.getElementById("goSignin");

const signinForm = document.getElementById("signinForm");
const signupForm = document.getElementById("signupForm");

async function enrollmentMode() {
    const response = await fetch("/api/auth/session", { credentials: "same-origin", cache: "no-store", redirect: "error" })
        .catch(() => null);
    if (response?.status === 401 || response?.status === 404) return "compatibility";

    const contentType = response?.headers.get("Content-Type")?.trim() ?? "";
    const jsonMediaType = /^application\/json(?:[ \t]*;[ \t]*[!#$%&'*+.^_`|~\da-z-]+=(?:[!#$%&'*+.^_`|~\da-z-]+|"(?:[^"\\\r\n]|\\[^\r\n])*"))*$/i;
    if (response?.status === 200 && jsonMediaType.test(contentType)) {
        const payload = await response.json().catch(() => null);
        if (payload && typeof payload === "object" && !Array.isArray(payload) &&
            Object.hasOwn(payload, "state") && Object.keys(payload).length === 1 &&
            ["anonymous", "verification_required", "restricted", "authenticated"].includes(payload.state)) {
            return "enforcing";
        }
    }
    throw new Error("Registration is unavailable right now. Please try again.");
}

function getContinueUrl(){
    const v = shell?.getAttribute("data-continue");
    return (v && v.trim()) ? v.trim() : "/home.html";
}

function showToast(msg){
    if (!toast) return;
    toast.textContent = msg;
    toast.classList.add("show");
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => toast.classList.remove("show"), 2400);
}

function setMode(signup){
    shell?.classList.toggle("right-active", !!signup);
}

goSignup?.addEventListener("click", () => setMode(true));
goSignin?.addEventListener("click", () => setMode(false));

async function postJson(url, data){
    // Obtain a fresh CSRF token before each authentication request.
    const { initCsrf } = await import("/js/api.js");
    const { data: csrf } = await initCsrf();

    const res = await fetch(url, {
        method: "POST",
        credentials: "same-origin",
        headers: {
            "Content-Type": "application/json",
            [csrf.headerName]: csrf.token
        },
        body: JSON.stringify(data)
    });

    if (url === "/api/auth/signup" && res.status === 202) {
        window.location.replace("/welcome/register");
        return null;
    }

    const ct = res.headers.get("content-type") || "";
    const body = ct.includes("application/json")
        ? await res.json().catch(() => null)
        : await res.text().catch(() => "");

    if (!res.ok){
        // Friendly errors if endpoints are not implemented
        if (res.status === 404){
            throw new Error("This feature is not enabled. Please use Google login.");
        }
        if (res.status === 409 && url === "/api/auth/login") {
            document.getElementById("clearSigninBtn").hidden = false;
            throw new Error("Sign out of the previous session, then try again.");
        }
        if (res.status === 401 || res.status === 403){
            throw new Error("Invalid credentials or not allowed.");
        }

        const msg = (body && body.message) ? body.message :
            (typeof body === "string" && body) ? body :
                `Request failed (${res.status})`;
        throw new Error(msg);
    }

    return body;
}

// ✅ Auto redirect if already logged in
async function redirectIfLoggedIn(){
    try{
        const res = await fetch("/api/me", { credentials: "same-origin" });

        if (!res.ok) return;
        const me = await res.json().catch(() => null);

        if (me && me.authenticated){
            window.location.href = getContinueUrl();   // ✅ HOME
        }
    }catch(_){}
}

signinForm?.addEventListener("submit", async (e) => {
    e.preventDefault();
    try{
        const email = document.getElementById("signinEmail")?.value?.trim() || "";
        const password = document.getElementById("signinPassword")?.value || "";

        if (!email || !password){
            showToast("❌ Enter email and password.");
            return;
        }

        await postJson("/api/auth/login", { email, password });
        showToast("✅ Signed in!");
        window.location.href = getContinueUrl();       // ✅ HOME
    }catch(err){
        showToast("❌ " + (err?.message || "Login failed"));
    }
});

signupForm?.addEventListener("submit", async (e) => {
    e.preventDefault();
    try{
        if (await enrollmentMode() === "enforcing") {
            window.location.replace("/welcome/register");
            return;
        }
        const name = document.getElementById("signupName")?.value?.trim() || "";
        const email = document.getElementById("signupEmail")?.value?.trim() || "";
        const password = document.getElementById("signupPassword")?.value || "";

        if (!name || !email || !password){
            showToast("❌ Please fill all fields.");
            return;
        }

        const result = await postJson("/api/auth/signup", { name, email, password });
        if (!result) return;
        showToast("✅ Account created!");
        window.location.href = "/profile.html";        // profile setup after signup
    }catch(err){
        showToast("❌ " + (err?.message || "Signup failed"));
    }
});

document.getElementById("clearSigninBtn")?.addEventListener("click", async () => {
    try {
        await postJson("/logout", {});
        window.location.replace("/index.html");
    } catch (_) {
        showToast("Could not sign out. Try again.");
    }
});

document.getElementById("forgotBtn")?.addEventListener("click", async (event) => {
    const emailInput = document.getElementById("signinEmail");
    const email = emailInput?.value.trim();
    if (!email || !emailInput.checkValidity()) {
        showToast("Enter your registered email address first.");
        emailInput?.focus();
        return;
    }
    const button = event.currentTarget;
    button.disabled = true;
    try {
        const result = await postJson("/api/auth/forgot", { email });
        showToast(result.message);
    } catch (_) {
        showToast("Password recovery is currently unavailable.");
    } finally {
        button.disabled = false;
    }
});

// Swipe support
let startX = null;
shell?.addEventListener("touchstart", (e) => {
    if (!e.touches || e.touches.length !== 1) return;
    startX = e.touches[0].clientX;
}, { passive: true });

shell?.addEventListener("touchend", (e) => {
    if (startX === null) return;
    const endX = (e.changedTouches && e.changedTouches[0]) ? e.changedTouches[0].clientX : startX;
    const dx = endX - startX;
    startX = null;
    if (Math.abs(dx) < 50) return;
    if (dx < 0) setMode(true);
    else setMode(false);
});

document.addEventListener("DOMContentLoaded", async () => {
    try {
        if (await enrollmentMode() === "enforcing") {
            window.location.replace("/welcome/signin");
            return;
        }
    } catch (_) {
        // Existing sign-in remains available; signup checks the mode again before sending credentials.
    }
    await redirectIfLoggedIn();
});
