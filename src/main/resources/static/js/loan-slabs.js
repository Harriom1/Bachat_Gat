document.addEventListener('DOMContentLoaded', () => {
  if (!Auth.isPresident()) return;
  const field = id => document.getElementById('loan-slabs-' + id);
  const scope = field('scope');
  const version = field('version');
  const body = field('body');
  const save = field('save');
  const add = field('add');
  let config;
  let loadId = 0;
  let saving = false;

  if (!Auth.isSuperAdmin()) scope.querySelector('[value="global"]').remove();

  function endpoint() {
    if (scope.value === 'global') return '/admin/loan-slabs';
    const groupId = Common.getSelectedGroupId();
    return groupId ? '/admin/loan-slabs?groupId=' + encodeURIComponent(groupId) : null;
  }

  function append(slab = {}, readOnly = false) {
    const row = body.insertRow();
    for (const [key, label, name] of [
      ['minimum', 'loanSlabMinimum', 'Minimum loan amount'],
      ['maximum', 'loanSlabMaximum', 'Maximum loan amount'],
      ['monthlyPrincipal', 'loanFixedPrincipal', 'Fixed monthly principal']
    ]) {
      const input = document.createElement('input');
      Object.assign(input, {type:'number', className:'form-control', name:key, value:slab[key] ?? '',
        min:key === 'monthlyPrincipal' ? '0.01' : '0', step:'0.01', required:true, disabled:readOnly});
      input.setAttribute('aria-label', Common.t(label, name));
      row.insertCell().append(input);
    }
    const remove = document.createElement('button');
    Object.assign(remove, {type:'button', className:'btn-outline-custom',
      textContent:Common.t('loanDeleteSlab', 'Delete slab'), disabled:readOnly});
    remove.onclick = () => {
      if (confirm(Common.t('loanConfirmSlabDelete', 'Remove this slab from the draft?'))) row.remove();
    };
    row.insertCell().append(remove);
  }

  function render() {
    body.replaceChildren();
    const historical = version.value !== '';
    const selected = historical
      ? config?.versions.find(item => String(item.configurationVersion) === version.value) : config?.applicable;
    add.disabled = save.disabled = !selected || historical || saving;
    if (!selected) return;
    for (const slab of selected.slabs) append(slab, historical);
    field('updated').textContent = Common.t('loanConfigVersion', 'Configuration version') + ' ' +
      selected.configurationVersion + ' · ' + (selected.updatedAt ? Common.formatDate(selected.updatedAt) : '—') +
      ' · ' + (selected.updatedBy || '—');
  }

  async function load() {
    const request = ++loadId;
    config = null;
    version.replaceChildren(new Option(Common.t('loanCurrentSlabs', 'Current applicable slabs'), ''));
    field('status').textContent = '';
    render();
    const url = endpoint();
    if (!url) return;
    try {
      const result = await api.request(url);
      if (request !== loadId) return;
      config = result;
      for (const item of config.versions) version.add(new Option(
        Common.t('loanConfigVersion', 'Configuration version') + ' ' + item.configurationVersion, item.configurationVersion));
      render();
    } catch (error) {
      if (request === loadId) field('status').textContent = error.message;
    }
  }

  scope.onchange = load;
  version.onchange = render;
  add.onclick = () => append();
  window.addEventListener('groupChanged', () => { if (scope.value === 'group') load(); });
  field('form').onsubmit = async event => {
    event.preventDefault();
    const url = endpoint();
    if (!config || !url || saving || !confirm(Common.t('loanConfirmSlabSave', 'Save a new slab configuration for future loans?'))) return;
    const request = loadId;
    const expectedVersion = scope.value === 'group' && config.applicable.scope === 'global'
      ? 0 : config.applicable.configurationVersion;
    const slabs = [...body.rows].map(row => Object.fromEntries(
      [...row.querySelectorAll('input')].map(input => [input.name, input.value])));
    saving = true;
    save.disabled = add.disabled = true;
    try {
      await api.request(url, {method:'PUT', body:{expectedVersion, slabs}});
      saving = false;
      if (request === loadId) {
        await load();
        if (request + 1 === loadId) Common.showToast(Common.t('loanSlabsSaved', 'Slabs saved.'), 'success');
      } else render();
    } catch (error) {
      saving = false;
      if (request === loadId) {
        save.disabled = add.disabled = false;
        field('status').textContent = error.message;
      } else render();
    }
  };
  field('panel').hidden = false;
  load();
});
