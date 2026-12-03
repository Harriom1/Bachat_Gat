(() => {
  const badge = document.querySelector('[data-subscriber-count]');
  if (!badge) return;

  const number = badge.querySelector('[data-subscriber-number]');
  const label = badge.querySelector('[data-subscriber-label]');
  const labels = {
    en: ['Active subscriber group', 'Active subscriber groups'],
    mr: ['सक्रिय सदस्य बचत गट', 'सक्रिय सदस्य बचत गट'],
    hi: ['सक्रिय सदस्य समूह', 'सक्रिय सदस्य समूह']
  };
  let count;

  function render() {
    if (count === undefined) return;

    const language = document.documentElement.lang;
    const locale = Object.hasOwn(labels, language) ? language : 'en';
    number.textContent = new Intl.NumberFormat(locale + '-IN').format(count);
    label.textContent = labels[locale][count === 1 ? 0 : 1];
    badge.hidden = false;
  }

  async function refresh() {
    try {
      const response = await fetch('/api/config/subscriber-count', { credentials: 'omit', cache: 'no-store' });
      if (!response.ok) return;
      const { activeSubscribers } = await response.json();
      if (!Number.isSafeInteger(activeSubscribers) || activeSubscribers < 0) return;

      count = activeSubscribers;
      render();
    } catch {
      // The landing page and sign-in remain usable if the count is unavailable.
    }
  }

  window.addEventListener('languageChanged', render);
  window.addEventListener('pageshow', event => {
    if (!event.persisted) return;
    count = undefined;
    badge.hidden = true;
    refresh();
  });
  refresh();
})();
