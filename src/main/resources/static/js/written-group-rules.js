'use strict';

document.addEventListener('DOMContentLoaded', () => {
  const adminPage = location.pathname.startsWith('/admin/');
  if (!Auth.requireAuth(adminPage ? 'ADMIN' : 'USER')) return;

  const form = document.getElementById('written-rules-form');
  const fields = document.getElementById('written-rules-fields');
  const inputs = document.getElementById('written-rules-inputs');
  const list = document.getElementById('published-rules-list');
  const content = document.getElementById('written-rules-content');
  const status = document.getElementById('written-rules-status');
  const download = document.getElementById('download-written-rules');
  const canEdit = adminPage && ['ADMIN', 'PRESIDENT'].includes(Auth.getUser().role);
  let publishedRules = [];
  let revision = 0;
  let endpoint;

  function addRule(value = '') {
    const row = document.createElement('li');
    const controls = document.createElement('div');
    controls.className = 'written-rule-field';
    const input = document.createElement('input');
    input.type = 'text';
    input.className = 'form-control';
    input.maxLength = 10000;
    input.value = value;
    const remove = document.createElement('button');
    remove.type = 'button';
    remove.className = 'btn-outline-custom';
    remove.textContent = 'Remove';
    remove.addEventListener('click', () => {
      const next = row.nextElementSibling || row.previousElementSibling;
      row.remove();
      Array.from(inputs.children).forEach((item, index) => labelRule(item, index + 1));
      if (next) next.querySelector('input').focus();
      else document.getElementById('add-written-rule').focus();
    });
    controls.append(input, remove);
    row.append(controls);
    inputs.append(row);
    labelRule(row, inputs.children.length);
    return input;
  }

  function labelRule(row, number) {
    row.querySelector('input').setAttribute('aria-label', 'Rule ' + number);
    row.querySelector('button').setAttribute('aria-label', 'Remove rule ' + number);
  }

  if (canEdit) {
    form.hidden = false;
    document.getElementById('add-written-rule').addEventListener('click', () => addRule().focus());
  }

  function displayRules(text) {
    publishedRules = (text || '').split(/\r?\n/).map(line => line.trim()).filter(Boolean);
    download.hidden = !publishedRules.length;
    if (canEdit) {
      inputs.replaceChildren();
      for (const rule of publishedRules.length ? publishedRules : ['']) addRule(rule);
    } else {
      list.replaceChildren();
      for (const rule of publishedRules) {
        const item = document.createElement('li');
        item.textContent = rule;
        list.append(item);
      }
      content.hidden = !publishedRules.length;
    }
    status.textContent = publishedRules.length || canEdit ? '' : 'Your group has not published any rules yet.';
  }

  async function loadRules() {
    const request = ++revision;
    download.hidden = true;
    const groupId = adminPage ? Common.getSelectedGroupId() : null;
    endpoint = adminPage
      ? (groupId ? '/admin/groups/' + encodeURIComponent(groupId) + '/written-rules' : null)
      : '/me/written-group-rules';
    if (canEdit) {
      inputs.replaceChildren();
      fields.disabled = true;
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
      if (canEdit) fields.disabled = false;
    } catch (error) {
      if (request === revision) status.textContent = error.message || 'Group rules could not be loaded.';
    }
  }

  if (canEdit) form.addEventListener('submit', async event => {
    event.preventDefault();
    if (!endpoint || fields.disabled) return;
    const request = revision;
    const text = Array.from(inputs.querySelectorAll('input'), field => field.value.trim()).filter(Boolean).join('\n');
    if (text.length > 10000) {
      status.textContent = 'Group rules must be 10,000 characters or fewer in total.';
      return;
    }
    fields.disabled = true;
    status.textContent = 'Saving group rules…';
    try {
      const result = await api.request(endpoint, { method: 'PUT', body: {text} });
      if (request !== revision) return;
      displayRules(result.text);
      status.textContent = 'Group rules saved.';
    } catch (error) {
      if (request === revision) status.textContent = error.message || 'Group rules could not be saved.';
    } finally {
      if (request === revision) fields.disabled = false;
    }
  });

  download.addEventListener('click', async () => {
    const table = document.createElement('table');
    const header = table.insertRow();
    header.insertCell().textContent = 'No.';
    header.insertCell().textContent = 'Group Rule';
    publishedRules.forEach((rule, index) => {
      const row = table.insertRow();
      row.insertCell().textContent = index + 1;
      row.insertCell().textContent = rule;
    });
    try {
      await Common.downloadTablesWorkbook([table], 'bachat-gat-rules.xlsx');
    } catch (error) {
      status.textContent = error.message || 'The rules could not be downloaded.';
    }
  });

  if (adminPage) window.addEventListener('groupChanged', loadRules);
  void loadRules();
});
