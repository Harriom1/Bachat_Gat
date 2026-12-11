
(() => {
  let firebaseApp;

  function loadScript(url) {
    return new Promise((resolve, reject) => {
      const script = document.createElement('script');
      script.src = url;
      script.onload = resolve;
      script.onerror = () => {
        script.remove();
        reject(new Error('Mobile verification could not load. Please try again.'));
      };
      document.head.append(script);
    });
  }

  async function initFirebase() {
    if (!window.firebase) {
      await loadScript('https://www.gstatic.com/firebasejs/10.12.5/firebase-app-compat.js');
    }
    if (!window.firebase.auth) {
      await loadScript('https://www.gstatic.com/firebasejs/10.12.5/firebase-auth-compat.js');
    }
    const response = await fetch('/api/config/firebase');
    const { emulatorUrl, message, ...config } = await response.json().catch(() => ({}));
    if (!response.ok) {
      throw new Error(message || 'Mobile verification is unavailable on this server.');
    }
    const app = window.firebase.apps.find(app => app.name === 'mobile-otp')
      ?? window.firebase.initializeApp(config, 'mobile-otp');
    if (emulatorUrl) app.auth().useEmulator(emulatorUrl);
    await app.auth().setPersistence(window.firebase.auth.Auth.Persistence.NONE);
    return { app, emulated: Boolean(emulatorUrl) };
  }

  function getFirebaseApp() {
    firebaseApp ??= initFirebase().catch(error => {
      firebaseApp = null;
      throw error;
    });
    return firebaseApp;
  }

  function explainSendError(error) {
    switch (error.code) {
      case 'auth/unauthorized-domain':
      case 'auth/captcha-check-failed':
        return 'Firebase could not verify this site. On localhost, start the Firebase Auth emulator.';
      case 'auth/operation-not-allowed':
      case 'auth/billing-not-enabled':
        return 'SMS is unavailable in this Firebase project. Check the phone sign-in and billing settings.';
      case 'auth/quota-exceeded':
      case 'auth/too-many-requests':
        return 'The SMS request limit was reached. Please wait before retrying.';
      case 'auth/network-request-failed':
        return 'Could not reach Firebase Auth. Check your connection or whether the local emulator is running.';
      default:
        return error.code ? 'Firebase could not send a code (' + error.code + ').' : error.message;
    }
  }

  document.querySelectorAll('[data-verify-mobile]').forEach(phone => {
    const panel = document.createElement('div');
    panel.className = 'mt-2';
    panel.innerHTML = '<button type="button" class="btn-outline-custom">Send SMS code</button>' +
      '<div class="form-group mt-2"><label class="form-label">Verification code (OTP)' +
      '<input class="form-control" type="text" inputmode="numeric" autocomplete="one-time-code" maxlength="6" ' +
      'placeholder="6-digit code" disabled></label> ' +
      '<button type="button" class="btn-outline-custom" disabled>Verify code</button></div>' +
      '<div role="status" aria-live="polite" class="small mt-1">Request a code to enable verification.</div><div></div>';
    phone.insertAdjacentElement('afterend', panel);

    const [send, verify] = panel.querySelectorAll('button');
    const code = panel.querySelector('input');
    const submit = phone.dataset.otpSubmit && document.getElementById(phone.dataset.otpSubmit);
    const status = panel.querySelector('[aria-live]');
    const captcha = panel.lastElementChild;
    const identifier = phone.dataset.otpIdentifier && document.getElementById(phone.dataset.otpIdentifier);
    let verifier;
    let confirmation;
    let token;
    let sentPhone;
    let generation = 0;

    function reset() {
      generation++;
      confirmation = token = sentPhone = null;
      code.value = '';
      code.disabled = verify.disabled = true;
      if (submit) submit.disabled = true;
      status.textContent = 'Request a code to enable verification.';
      send.textContent = 'Send SMS code';
      send.disabled = false;
      phone.dispatchEvent(new Event('mobile-verification-change'));
    }

    phone.verifiedMobileToken = () => phone.value.trim() === sentPhone ? token : null;
    if (submit) submit.disabled = true;
    phone.addEventListener('input', reset);
    phone.form?.addEventListener('reset', reset);

    send.addEventListener('click', async () => {
      if (identifier && (!identifier.value.trim() || !identifier.reportValidity())) {
        status.textContent = 'Enter your username, mobile number, or Login ID first.';
        identifier.focus();
        return;
      }
      const mobile = phone.value.trim();
      if (!/^[6-9]\d{9}$/.test(mobile)) {
        status.textContent = 'Enter a valid 10-digit mobile number.';
        phone.focus();
        return;
      }
      reset();
      const request = generation;
      send.disabled = true;
      try {
        const { app, emulated } = await getFirebaseApp();
        if (request !== generation) return;
        verifier?.clear();
        captcha.replaceChildren();
        verifier = new window.firebase.auth.RecaptchaVerifier(captcha, { size: 'invisible' }, app);
        const result = await app.auth().signInWithPhoneNumber('+91' + mobile, verifier);
        if (request !== generation) return;
        confirmation = result;
        sentPhone = mobile;
        code.disabled = verify.disabled = false;
        send.textContent = 'Resend code';
        status.textContent = emulated
          ? 'Local test mode. Enter the code shown in the Firebase Auth emulator terminal.'
          : 'Enter the six-digit code sent to this mobile number.';
        code.focus();
      } catch (error) {
        if (request === generation) status.textContent = explainSendError(error);
      } finally {
        if (request === generation) send.disabled = false;
      }
    });

    code.addEventListener('keydown', event => {
      if (event.key === 'Enter') {
        event.preventDefault();
        verify.click();
      }
    });

    verify.addEventListener('click', async () => {
      if (!confirmation || !/^\d{6}$/.test(code.value.trim())) {
        status.textContent = 'Enter the six-digit SMS code.';
        code.focus();
        return;
      }
      const request = generation;
      verify.disabled = send.disabled = true;
      try {
        const credential = await confirmation.confirm(code.value.trim());
        const idToken = await credential.user.getIdToken();
        const { app } = await getFirebaseApp();
        await app.auth().signOut();
        if (request !== generation) return;
        token = idToken;
        code.value = '';
        code.disabled = true;
        if (submit) submit.disabled = false;
        status.textContent = 'Mobile number verified.';
        phone.dispatchEvent(new Event('mobile-verification-change'));
      } catch {
        if (request === generation) status.textContent = 'The code is invalid or expired. Try again or resend it.';
      } finally {
        if (request === generation) {
          verify.disabled = code.disabled;
          send.disabled = false;
        }
      }
    });
  });
})();
