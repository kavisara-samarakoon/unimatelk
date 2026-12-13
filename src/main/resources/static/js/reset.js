import { initCsrf } from "/js/api.js";

const form = document.getElementById("resetForm");
const message = document.getElementById("msg");
const submit = form.querySelector('button[type="submit"]');
let token = new URLSearchParams(window.location.hash.slice(1)).get("token");
window.history.replaceState(null, "", window.location.pathname);

if (!/^[A-Za-z0-9_-]{43}$/.test(token ?? "")) {
    token = null;
    submit.disabled = true;
    message.textContent = "This reset link is invalid. Request a new link from the sign-in page.";
}

form.addEventListener("submit", async (event) => {
    event.preventDefault();
    if (!token) return;
    const password = document.getElementById("newPassword").value;
    if ([...password].length < 8 || new TextEncoder().encode(password).length > 72 || !password.trim()) {
        message.textContent = "Use at least 8 characters and at most 72 UTF-8 bytes.";
        return;
    }
    if (password !== document.getElementById("confirmPassword").value) {
        message.textContent = "Passwords do not match.";
        return;
    }
    submit.disabled = true;
    try {
        const { data: csrf } = await initCsrf();
        const response = await fetch("/api/auth/reset", {
            method: "POST",
            credentials: "same-origin",
            cache: "no-store",
            headers: { "Content-Type": "application/json", [csrf.headerName]: csrf.token },
            body: JSON.stringify({ token, newPassword: password })
        });
        if (response.ok) {
            token = null;
            form.reset();
            window.location.replace("/index.html");
            return;
        }
        if (response.status === 400) {
            message.textContent = "This reset link is invalid or expired. Request a new link.";
        } else if (response.status === 429) {
            message.textContent = "Too many attempts. Try again later.";
        } else {
            message.textContent = "Password recovery is currently unavailable.";
        }
    } catch (_) {
        message.textContent = "Password recovery is currently unavailable.";
    } finally {
        if (token) submit.disabled = false;
    }
});
