
(() => {
  const login = document.getElementById('form-common-login');
  const form = document.getElementById('password-reset-form');
  const identifier = document.getElementById('reset-identifier');
  const phone = document.getElementById('reset-mobile');
  const passwordFields = document.getElementById('reset-password-fields');
  const password = document.getElementById('reset-new-password');
  const confirm = document.getElementById('reset-confirm-password');
  const status = document.getElementById('reset-password-status');
  const save = document.getElementById('save-new-password');

  function close() {
    form.reset();
    status.textContent = '';
    form.hidden = true;
    login.hidden = false;
    document.getElementById('login-username').focus();
  }

  document.getElementById('open-password-reset').addEventListener('click', () => {
    identifier.value = document.getElementById('login-username').value.trim();
    if (/^[6-9]\d{9}$/.test(identifier.value)) phone.value = identifier.value;
    login.hidden = true;
    form.hidden = false;
    (identifier.value ? phone : identifier).focus();
  });
  document.getElementById('close-password-reset').addEventListener('click', close);
  phone.addEventListener('mobile-verification-change', () => {
    const verified = Boolean(phone.verifiedMobileToken());
    passwordFields.hidden = passwordFields.disabled = !verified;
    if (verified) {
      password.focus();
    } else {
      password.value = confirm.value = '';
    }
  });

  form.addEventListener('submit', async event => {
    event.preventDefault();
    const token = phone.verifiedMobileToken();
    if (!token) return;
    if (password.value !== confirm.value) {
      status.textContent = 'The passwords do not match.';
      confirm.focus();
      return;
    }

    save.disabled = true;
    status.textContent = '';
    try {
      const response = await fetch('/api/auth/forgot-password/reset', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          identifier: identifier.value.trim(),
          mobileNumber: phone.value.trim(),
          mobileVerificationToken: token,
          newPassword: password.value,
          confirmPassword: confirm.value
        })
      });
      const body = await response.json().catch(() => ({}));
      if (!response.ok || !body.data?.username) {
        throw new Error(body.message || 'Could not reset your password. Check the details and try again.');
      }
      document.dispatchEvent(new CustomEvent('password-recovered', { detail: body.data }));
      document.getElementById('login-username').value = body.data.username;
      const signInPassword = document.getElementById('login-password');
      signInPassword.value = '';
      close();
      signInPassword.focus();
      Common.showToast('Password updated. Sign in with your new password.', 'success');
    } catch (error) {
      status.textContent = error.message;
    } finally {
      save.disabled = false;
    }
  });
})();
