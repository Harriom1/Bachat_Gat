'use strict';

document.addEventListener('DOMContentLoaded', () => {
  const adminPage = location.pathname.startsWith('/admin/');
  if (!Auth.requireAuth(adminPage ? 'ADMIN' : 'USER')) return;

  const form = document.getElementById('written-rules-form');
  const input = document.getElementById('written-rules-input');
  const content = document.getElementById('written-rules-content');
  const status = document.getElementById('written-rules-status');
  const button = form?.querySelector('button[type="submit"]');
  const download = document.getElementById('download-written-rules');
  const canEdit = adminPage && ['ADMIN', 'PRESIDENT'].includes(Auth.getUser().role);
  let publishedText = '';
  let revision = 0;
  let endpoint;

  if (canEdit) form.hidden = false;

  function displayRules(text) {
    publishedText = text;
    download.hidden = !text;
    if (canEdit) {
      input.value = text;
    } else {
      content.textContent = text;
      content.hidden = !text;
    }
    status.textContent = text || canEdit ? '' : 'Your group has not published any rules yet.';
  }

  async function loadRules() {
    const request = ++revision;
    download.hidden = true;
    const groupId = adminPage ? Common.getSelectedGroupId() : null;
    endpoint = adminPage
      ? (groupId ? '/admin/groups/' + encodeURIComponent(groupId) + '/written-rules' : null)
      : '/me/written-group-rules';
    if (canEdit) {
      input.value = '';
      button.disabled = true;
    }
    content.hidden = true;
    if (!endpoint) {
      status.textContent = 'Select a group to view its rules.';
      return;
    }
    status.textContent = 'Loading group rules…';
    try {
      const result = await api.request(endpoint);
      if (request !== revision) return;
      displayRules(result.text);
      if (canEdit) button.disabled = false;
    } catch (error) {
      if (request === revision) status.textContent = error.message || 'Group rules could not be loaded.';
    }
  }

  if (canEdit) form.addEventListener('submit', async event => {
    event.preventDefault();
    if (!endpoint || button.disabled) return;
    const request = revision;
    const text = input.value;
    button.disabled = true;
    input.readOnly = true;
    status.textContent = 'Saving group rules…';
    try {
      const result = await api.request(endpoint, { method: 'PUT', body: {text} });
      if (request !== revision) return;
      displayRules(result.text);
      status.textContent = 'Group rules saved.';
    } catch (error) {
      if (request === revision) status.textContent = error.message || 'Group rules could not be saved.';
    } finally {
      input.readOnly = false;
      if (request === revision) button.disabled = false;
    }
  });

  download.addEventListener('click', async () => {
    const table = document.createElement('table');
    table.insertRow().insertCell().textContent = 'Group Rules';
    for (const line of publishedText.split(/\r?\n/)) {
      table.insertRow().insertCell().textContent = line;
    }
    try {
      await Common.downloadTablesWorkbook([table], 'bachat-gat-rules.xlsx');
    } catch (error) {
      status.textContent = error.message || 'The rules could not be downloaded.';
    }
  });

  if (adminPage) window.addEventListener('groupChanged', loadRules);
  void loadRules();
});
