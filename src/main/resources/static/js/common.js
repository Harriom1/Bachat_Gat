/**
 * Common Utilities, Formatting, and UI Component Initializers
 */

const Common = {
  /**
   * Formats a numeric amount in Indian Currency format: e.g. ₹1,00,000.00
   */
  formatINR(amount) {
    if (amount === undefined || amount === null || isNaN(amount)) {
      return '₹0';
    }
    const num = Number(amount);
    const hasDecimals = (num % 1 !== 0);
    return new Intl.NumberFormat(this.getLocale(), {
      style: 'currency',
      currency: 'INR',
      minimumFractionDigits: hasDecimals ? 2 : 0,
      maximumFractionDigits: hasDecimals ? 2 : 0
    }).format(num);
  },

  memberSavingsBalance(member) {
    if (!member) return null;
    const stored = Number(member.totalSavingsBalance ?? member.totalSavings ?? 0);
    if (member.status === 'EXITED') return stored;
    return member.currentShareBalance != null
      ? Number(member.currentShareBalance)
      : stored + Number(member.totalOtherIncomeDistributed ?? 0);
  },

  formatIndianCurrency(amount) {
    return this.formatINR(amount);
  },

  /**
   * Loan-ledger formatting. Loan calculations retain paise, so the ledger
   * must show two decimals; whole-rupee cash collection is a separate flow.
   */
  formatLoanCurrency(amount) {
    if (amount === undefined || amount === null || isNaN(amount)) {
      return '₹0.00';
    }
    return new Intl.NumberFormat(this.getLocale(), {
      style: 'currency',
      currency: 'INR',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2
    }).format(Number(amount));
  },

  nextInstallmentBalance(schedule) {
    for (const row of schedule || []) {
      if (['PAID', 'SETTLED', 'COMPLETED'].includes(String(row.status).toUpperCase())) continue;
      const balance = Number(row.totalDue ?? row.emiAmount ?? 0) - Number(row.paidAmount ?? 0);
      if (balance > 0) return Math.round(balance * 100) / 100;
    }
    return 0;
  },

  formatMonthlyRate(rate) {
    if (rate == null || !Number.isFinite(Number(rate))) return '—';
    return new Intl.NumberFormat(this.getLocale(), {maximumFractionDigits: 4}).format(Number(rate)) + '% / month';
  },

  formatMonthlyLoanRate(loan) {
    const rate = loan.interestRate;
    if (rate == null) return this.formatMonthlyRate(null);
    return this.formatMonthlyRate(String(loan.interestRateBasis).toUpperCase() === 'MONTHLY' ? rate : Number(rate) / 12);
  },

  /** Human-facing member number, scoped to the member's own group. */
  getGroupScopedMemberRegistrationId(member) {
    const memberId = String(member?.memberId || '');
    const match = memberId.match(/-M(\d+)$/i);
    if (!match) return member?.registrationId || member?.memberId || '-';
    return `MEM-${new Date().getFullYear()}-${String(parseInt(match[1], 10)).padStart(6, '0')}`;
  },

  formatCurrency(amount) {
    return this.formatINR(amount);
  },

  /**
   * Formats a date string into Indian DD/MM/YYYY format
   */
  formatDate(dateStr) {
    if (!dateStr) return '-';
    try {
      const d = new Date(dateStr);
      if (isNaN(d.getTime())) return dateStr;
      return d.toLocaleDateString(this.getLocale(), {
        day: '2-digit',
        month: '2-digit',
        year: 'numeric'
      });
    } catch (e) {
      return dateStr;
    }
  },

  /**
   * Formats a date string into Indian DD/MM/YYYY HH:mm format
   */
  formatDateTime(dateStr) {
    if (!dateStr) return '-';
    try {
      const d = new Date(dateStr);
      if (isNaN(d.getTime())) return dateStr;
      return d.toLocaleDateString(this.getLocale(), {
        day: '2-digit',
        month: '2-digit',
        year: 'numeric'
      }) + ' ' + d.toLocaleTimeString(this.getLocale(), {
        hour: '2-digit',
        minute: '2-digit'
      });
    } catch (e) {
      return dateStr;
    }
  },

  getLocale() {
    const lang = window.i18n?.currentLang || localStorage.getItem('app_lang') || 'en';
    return lang === 'mr' ? 'mr-IN' : (lang === 'hi' ? 'hi-IN' : 'en-IN');
  },

  t(key, fallback = '') {
    return window.i18n && typeof window.i18n.t === 'function'
      ? window.i18n.t(key, fallback)
      : (fallback || key || '');
  },

  /**
   * Returns localized month name for month index (1-12)
   */
  getMonthName(monthNum, lang = null) {
    const m = parseInt(monthNum);
    if (!m || m < 1 || m > 12) return String(monthNum || '');
    const monthKeys = ['', 'monthJan', 'monthFeb', 'monthMar', 'monthApr', 'monthMay', 'monthJun', 'monthJul', 'monthAug', 'monthSep', 'monthOct', 'monthNov', 'monthDec'];
    const key = monthKeys[m];
    if (key && window.i18n && typeof window.i18n.t === 'function') {
      const translated = window.i18n.t(key);
      if (translated && translated !== key) return translated;
    }
    const defaultEn = ['', 'January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
    return defaultEn[m] || String(monthNum);
  },

  getMonthShortName(monthNum, lang = null) {
    return this.getMonthName(monthNum, lang);
  },

  getAssignedGroupId() {
    const user = window.Auth?.getUser();
    const role = (user?.role || '').toUpperCase();
    return ['ADMIN', 'PRESIDENT', 'SECRETARY', 'TREASURER'].includes(role) ? user.groupId || null : null;
  },

  getSelectedGroupId() {
    const assignedGroupId = this.getAssignedGroupId();
    if (assignedGroupId) return assignedGroupId;

    const select = document.getElementById('active-group-select');
    if (select?.value) return select.value;

    const user = window.Auth?.getUser();
    return localStorage.getItem('activeGroupId') || (user ? user.groupId : 'bg-001');
  },

  /**
   * Returns HTML status badge with appropriate color theme
   */
  getStatusBadge(status) {
    if (!status) return '';
    const s = String(status).toUpperCase();
    let badgeClass = 'badge-pending';

    if (['PAID', 'ACTIVE', 'APPROVED', 'COMPLETED', 'VERIFIED'].includes(s)) {
      badgeClass = 'badge-paid';
    } else if (['PARTIAL', 'PARTIALLY_PAID'].includes(s)) {
      badgeClass = 'badge-partial';
    } else if (['OVERDUE', 'REJECTED', 'SUSPENDED'].includes(s)) {
      badgeClass = 'badge-overdue';
    } else if (['UPCOMING'].includes(s)) {
      badgeClass = 'badge-pending';
    } else if (['INACTIVE', 'EXITED', 'CANCELLED', 'CLOSED'].includes(s)) {
      badgeClass = 'badge-inactive';
    }

    const label = window.i18n ? window.i18n.translateStatus(s) : s;
    return `<span class="status-chip ${badgeClass}">${this.escapeHtml(label)}</span>`;
  },

  loanInstallmentStatus(loan) {
    if (this.isCompletedLoan(loan) && !loan.replacementLoanId) return 'COMPLETED';
    return loan.installmentStatus ?? (loan.status === 'PARTIALLY_PAID' ? 'ACTIVE' : loan.status);
  },

  getLoanStatusBadge(status, customLabel = null) {
    const value = String(status || 'UPCOMING').toUpperCase();
    const statuses = {
      CLOSED: ['closed', 'Closed', 'complete'],
      COMPLETED: ['completed', 'Completed', 'complete'],
      PAID: ['paid', 'Paid', 'complete'],
      SETTLED: ['loanStatusSettled', 'Settled', 'complete'],
      ACTIVE: ['active', 'Active', 'current'],
      OVERDUE: ['overdue', 'Overdue', 'late'],
      PARTIAL: ['loanStatusPartial', 'Partially paid', 'current'],
      PARTIALLY_PAID: ['loanStatusPartial', 'Partially paid', 'current'],
      DUE: ['due', 'Due', 'waiting'],
      UPCOMING: ['upcoming', 'Upcoming', 'waiting'],
      PENDING: ['pending', 'Pending', 'waiting'],
      APPROVED: ['approved', 'Approved', 'current'],
      CANCELLED: ['loanStatusCancelled', 'Cancelled', 'waiting']
    };
    const [key, label, tone] = statuses[value] || ['', value, 'waiting'];
    const text = this.escapeHtml(customLabel || this.t(key, label));
    const icon = tone === 'complete' ? '<span aria-hidden="true">✓</span> ' : '';
    return '<span class="loan-status-label loan-status-' + tone + '">' + icon + text + '</span>';
  },

  isCompletedLoan(loan) {
    return ['COMPLETED', 'CLOSED'].includes(loan.status) && Number(loan.totalOutstanding ?? 0) === 0;
  },

  getRoleDisplayName(roleOrUser, lang = null) {
    const currentLang = lang || (window.i18n ? window.i18n.currentLang : (localStorage.getItem('app_lang') || 'en'));
    let roleStr = '';
    let designationStr = '';
    if (typeof roleOrUser === 'object' && roleOrUser !== null) {
      designationStr = roleOrUser.designation || '';
      roleStr = roleOrUser.role || '';
    } else {
      roleStr = String(roleOrUser || '');
    }

    const key = (designationStr || roleStr).toUpperCase();
    if (key.includes('PRESIDENT') || key === 'ADMIN' || key === 'GROUP_ADMIN') {
      if (currentLang === 'mr') return 'अध्यक्ष';
      if (currentLang === 'hi') return 'अध्यक्ष';
      return 'President';
    }
    if (key.includes('SECRETARY')) {
      if (currentLang === 'mr') return 'सचिव';
      if (currentLang === 'hi') return 'सचिव';
      return 'Secretary';
    }
    if (key.includes('TREASURER')) {
      if (currentLang === 'mr') return 'खजिनदार';
      if (currentLang === 'hi') return 'कोषाध्यक्ष';
      return 'Treasurer';
    }
    if (key.includes('SUPER_ADMIN')) {
      if (currentLang === 'mr') return 'सुपर ॲडमिन';
      if (currentLang === 'hi') return 'सुपर एडमिन';
      return 'Super Admin';
    }
    if (key.includes('MEMBER') || key.includes('USER')) {
      if (currentLang === 'mr') return 'सदस्य';
      if (currentLang === 'hi') return 'सदस्य';
      return 'Member';
    }
    return roleStr || 'Member';
  },

  getRoleBadge(roleOrUser, lang = null) {
    const title = this.getRoleDisplayName(roleOrUser, lang);
    let key = '';
    if (typeof roleOrUser === 'object' && roleOrUser !== null) {
      key = (roleOrUser.designation || roleOrUser.role || '').toUpperCase();
    } else {
      key = String(roleOrUser || '').toUpperCase();
    }
    let badgeColor = 'background: #eff6ff; color: #1d4ed8; border: 1px solid #bfdbfe;';
    if (key.includes('PRESIDENT') || key === 'ADMIN' || key === 'GROUP_ADMIN') {
      badgeColor = 'background: #fdf2f8; color: #be185d; border: 1px solid #fbcfe8;';
    } else if (key.includes('SECRETARY')) {
      badgeColor = 'background: #f0fdf4; color: #15803d; border: 1px solid #bbf7d0;';
    } else if (key.includes('TREASURER')) {
      badgeColor = 'background: #fefce8; color: #a16207; border: 1px solid #fef08a;';
    }
    return `<span style="display: inline-block; padding: 2px 8px; border-radius: 9999px; font-size: 0.75rem; font-weight: 700; ${badgeColor}">${title}</span>`;
  },

  /**
   * Shows a clean toast notification banner
   */
  showToast(message, type = 'success') {
    let container = document.getElementById('toast-container');
    if (!container) {
      container = document.createElement('div');
      container.id = 'toast-container';
      document.body.appendChild(container);
    }

    const toast = document.createElement('div');
    toast.className = `toast-alert toast-${type}`;
    toast.setAttribute('role', type === 'danger' ? 'alert' : 'status');
    toast.textContent = message;

    container.appendChild(toast);

    setTimeout(() => toast.remove(), 4000);
  },

  /**
   * Cross-page reliable modal opener that properly overcomes !important CSS rules
   */
  openModal(modalIdOrEl) {
    const el = typeof modalIdOrEl === 'string' ? document.getElementById(modalIdOrEl) : modalIdOrEl;
    if (!el) return;
    el.classList.add('show', 'active');
    el.style.setProperty('display', 'flex', 'important');
  },

  /**
   * Cross-page reliable modal closer
   */
  closeModal(modalIdOrEl) {
    const el = typeof modalIdOrEl === 'string' ? document.getElementById(modalIdOrEl) : modalIdOrEl;
    if (!el) return;
    el.classList.remove('show', 'active', 'open');
    el.style.setProperty('display', 'none', 'important');
  },

  /**
   * Escape HTML entities to prevent XSS and rendering errors
   */
  escapeHtml(str) {
    if (str === null || str === undefined) return '';
    return String(str).replace(/[&<>"']/g, m => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[m]));
  },

  /**
   * Global modal dismisser: binds clicks on all ✕ close buttons, backdrop clicks, and Escape key
   */
  initModalListeners() {
    // 1. Click listener for ✕ buttons and backdrops
    document.addEventListener('click', (e) => {
      // Check if clicked close button or inside close button (e.g. icon/text)
      const closeBtn = e.target.closest('.btn-close-modal, .modal-close-btn, .close-modal, [data-dismiss="modal"], .modal-close, .btn-close');
      if (closeBtn) {
        e.preventDefault();
        e.stopPropagation();
        const modal = closeBtn.closest('.modal-backdrop, .modal-overlay, .modal, .modal-dialog, [id^="modal-"], [id$="-modal"]');
        if (modal) {
          Common.closeModal(modal);
        }
        return;
      }

      // Check if clicking directly on the backdrop/overlay
      if (e.target.classList.contains('modal-backdrop') || e.target.classList.contains('modal-overlay')) {
        Common.closeModal(e.target);
      }
    });

    // 2. Escape key closes open modals
    document.addEventListener('keydown', (e) => {
      if (e.key === 'Escape' || e.key === 'Esc') {
        const openModals = document.querySelectorAll('.modal-backdrop.show, .modal-backdrop.active, .modal-overlay.show, .modal-overlay.active, .modal-backdrop[style*="flex"], .modal-overlay[style*="flex"]');
        openModals.forEach(m => Common.closeModal(m));
      }
    });
  },
  /**
   * Safe text renderer to prevent raw 'undefined', 'null', 'NaN', '[object Object]'
   */
  text(val, fallback = '-') {
    if (val === undefined || val === null || val === 'undefined' || val === 'null' || Number.isNaN(val)) {
      return fallback;
    }
    if (typeof val === 'object') {
      return fallback;
    }
    const str = String(val).trim();
    return str.length === 0 ? fallback : str;
  },

  /**
   * Resolves localized name for a group or member based on active language
   */
  getLocalizedGroupName(group, lang = null) {
    if (!group) return '-';
    const currentLang = lang || (window.i18n ? window.i18n.currentLang : (localStorage.getItem('app_lang') || 'en'));
    if (currentLang === 'mr' && group.groupNameMr && group.groupNameMr.trim()) {
      return group.groupNameMr.trim();
    }
    if (currentLang === 'hi' && group.groupNameHi && group.groupNameHi.trim()) {
      return group.groupNameHi.trim();
    }
    return group.groupName || group.name || group.groupCode || '-';
  },

  getLocalizedMemberName(member, lang = null) {
    if (!member) return '-';
    const currentLang = lang || (window.i18n ? window.i18n.currentLang : (localStorage.getItem('app_lang') || 'en'));
    if (currentLang === 'mr' && member.fullNameMr && member.fullNameMr.trim()) {
      return member.fullNameMr.trim();
    }
    if (currentLang === 'hi' && member.fullNameHi && member.fullNameHi.trim()) {
      return member.fullNameHi.trim();
    }
    return member.fullName || member.name || '-';
  },

  /**
   * Sets the assigned group for office bearers and loads choices for group switchers.
   * Pulls clean dropdown data from /api/admin/groups/dropdown.
   * Auto-refreshes when language changes.
   */
  async initGroupSelector() {
    if (!Auth.isAuthenticated()) return;

    const assignedGroupId = this.getAssignedGroupId();
    if (assignedGroupId) {
      const wrappers = document.querySelectorAll('.app-topbar .group-selector-wrap');
      if (!wrappers.length) return;
      localStorage.setItem('activeGroupId', assignedGroupId);
      wrappers.forEach(wrapper => {
        wrapper.hidden = true;
        const select = wrapper.querySelector('select');
        if (!select) return;
        select.disabled = true;
        if (select.value !== assignedGroupId) {
          select.replaceChildren(new Option('', assignedGroupId, true, true));
        }
      });
      return;
    }

    const selects = document.querySelectorAll('#active-group-select:not([data-member-group-select]), .group-select:not([data-member-group-select])');
    if (!selects.length) return;

    try {
      const groups = (await api.getGroupDropdown()) || [];
      const currentLang = window.i18n ? window.i18n.currentLang : (localStorage.getItem('app_lang') || 'en');
      let activeGroupId = localStorage.getItem('activeGroupId');


      // Ensure activeGroupId is valid in current list
      if (!groups.some(g => g.id === activeGroupId)) {
        activeGroupId = groups.length > 0 ? groups[0].id : null;
        if (activeGroupId) {
          localStorage.setItem('activeGroupId', activeGroupId);
        }
      }

      selects.forEach(select => {
        select.innerHTML = '';
        if (groups.length === 0) {
          const opt = document.createElement('option');
          opt.value = activeGroupId || '';
          opt.textContent = window.i18n ? window.i18n.t('noGroupAssigned', 'No Groups Available') : 'No Groups Available';
          select.appendChild(opt);
          return;
        }

        groups.forEach(g => {
          const opt = document.createElement('option');
          opt.value = g.id;
          const locName = Common.getLocalizedGroupName(g, currentLang);
          const codePrefix = g.groupCode ? `${g.groupCode} - ` : '';
          opt.textContent = `${codePrefix}${locName}`;
          if (g.id === activeGroupId) {
            opt.selected = true;
          }
          select.appendChild(opt);
        });


        // Bind change listener once
        if (!select.dataset.groupBound) {
          select.dataset.groupBound = 'true';
          select.addEventListener('change', (e) => {
            const newGroupId = e.target.value;
            localStorage.setItem('activeGroupId', newGroupId);
            // Sync any other group selects on page
            selects.forEach(s => { if (s !== e.target) s.value = newGroupId; });
            window.dispatchEvent(new CustomEvent('groupChanged', { detail: { groupId: newGroupId } }));
          });
        }
      });
    } catch (e) {
      console.warn('Failed to load group dropdown options:', e);
    }
  },

  /**
   * Initializes common topbar profile, sidebar navigation, and mobile menu
   */
  initShell() {
    const user = Auth.getUser();
    if (user) {
      // Role-specific sidebar adjustments
      if (user.role === 'SUPER_ADMIN') {

        // Redirect away from daily operational dashboard to Super Admin dashboard
        const currentPath = window.location.pathname;
        if (currentPath.endsWith('/admin/dashboard.html') || currentPath.endsWith('/admin/')) {
          window.location.href = '/admin/super-dashboard.html';
          return;
        }

        // Render simplified Super Admin sidebar navigation
        const sidebarMenu = document.querySelector('.sidebar-menu');
        if (sidebarMenu) {
          sidebarMenu.innerHTML = `
            <li class="menu-category">ADMINISTRATION</li>
            <li><a href="/admin/super-dashboard.html" class="menu-item ${currentPath.includes('super-dashboard.html') ? 'active' : ''}"><i class="bi bi-grid-1x2-fill menu-icon"></i><span data-i18n="superDashboard">Super Dashboard</span></a></li>
            <li><a href="/admin/groups.html" class="menu-item ${currentPath.includes('groups.html') ? 'active' : ''}"><i class="bi bi-buildings-fill menu-icon"></i><span data-i18n="groups">Group Management</span></a></li>
            <li><a href="/admin/admins.html" class="menu-item ${currentPath.includes('admins.html') ? 'active' : ''}"><i class="bi bi-person-badge-fill menu-icon"></i><span data-i18n="clientAdmins">Client Admins</span></a></li>
            <li><a href="/admin/members.html" class="menu-item ${currentPath.includes('members.html') ? 'active' : ''}"><i class="bi bi-people-fill menu-icon"></i><span data-i18n="members">All Members</span></a></li>
            <li class="menu-category">SYSTEM</li>
            <li><a href="/admin/audit-logs.html" class="menu-item ${currentPath.includes('audit-logs.html') ? 'active' : ''}"><i class="bi bi-shield-lock-fill menu-icon"></i><span data-i18n="auditLogs">Audit Logs</span></a></li>
          `;
          if (window.i18n && window.i18n.applyTranslations) {
            window.i18n.applyTranslations();
          }
        }
      } else if (user.role === 'ADMIN') {
        // Hide Super-Admin exclusive links if any exist in DOM
        document.querySelectorAll('.super-admin-only').forEach(el => el.remove());
      }
    }

    if (user) this.initAccountControls(user);
    this.initSidebar();

    // Logout button bindings
    document.querySelectorAll('.btn-logout').forEach(btn => {
      btn.addEventListener('click', (e) => {
        e.preventDefault();
        Auth.logout();
      });
    });

    // Auto-initialize group dropdowns on admin pages
    this.initGroupSelector();

    // Universal modal close listeners (✕ buttons, backdrop click, Escape key)
    this.initModalListeners();

    // Page scripts often populate tables after shell initialization. The
    // observer below adds labels to those rows when they appear on mobile.
    this.initMobileBottomNav();
    this.initResponsiveTables();

    window.addEventListener('languageChanged', () => this.initGroupSelector());
  },

  initAccountControls(user) {
    const topbar = document.querySelector('.app-topbar .topbar-right');
    if (!topbar) return;

    const oldProfile = topbar.querySelector('.user-dropdown');
    const oldLanguage = topbar.querySelector('.lang-selector, #rules-language');
    const account = document.createElement('details');
    account.className = 'account-control';
    const isMemberPortal = window.location.pathname.startsWith('/user/');
    account.innerHTML = `
      <summary class="account-trigger" aria-label="Account settings" aria-describedby="current-user-role">
        <span class="account-avatar"><i class="bi bi-person-fill" aria-hidden="true"></i></span>
        <span id="current-user-role" class="account-role"></span>
      </summary>
      <div class="account-panel">
        <div class="account-identity">
          <strong id="current-user-name"></strong>
          <span class="ui-chip account-panel-role"></span>
        </div>
        ${isMemberPortal ? `<a class="account-link" href="/user/profile.html">
          <i class="bi bi-person" aria-hidden="true"></i> <span data-i18n="myProfile">My Profile</span>
        </a>
        <a class="account-link" href="/user/documents.html">
          <i class="bi bi-folder" aria-hidden="true"></i> <span data-i18n="documents">Documents</span>
        </a>` : `<details class="account-profile">
          <summary><i class="bi bi-person" aria-hidden="true"></i> <span data-i18n="profile">Profile</span></summary>
          <dl><dt data-i18n="username">Username</dt><dd class="account-username"></dd></dl>
          <a href="/admin/settings.html#form-user-username" data-i18n="settings">Settings</a>
        </details>`}
        <a class="account-link" href="${isMemberPortal ? '/user/settings.html#form-user-password' : '/admin/settings.html#form-change-password'}">
          <i class="bi bi-key" aria-hidden="true"></i> <span data-i18n="changePassword">Change Password</span>
        </a>
        <label class="account-language"><span data-i18n="language">Language</span></label>
      </div>
    `;
    const freshness = document.getElementById('dashboard-freshness');
    if (freshness) account.querySelector('summary').appendChild(freshness);
    oldProfile?.remove();
    topbar.appendChild(account);
    const groupPresident = !isMemberPortal && Auth.isPresident() && !Auth.isSuperAdmin();
    if (Auth.isAuthenticated() && ((isMemberPortal && Auth.isUser()) || groupPresident)) {
      this.initPortalNotifications(user, account, isMemberPortal);
    }

    const languageLabel = account.querySelector('.account-language');
    const language = oldLanguage || document.createElement('select');
    if (!oldLanguage) {
      language.className = 'lang-selector form-select';
      language.innerHTML = '<option value="en">English</option><option value="mr">मराठी</option><option value="hi">हिन्दी</option>';
    }
    language.removeAttribute('aria-label');
    languageLabel.appendChild(language);

    const languageCode = () => window.i18n?.currentLang || localStorage.getItem('app_lang') || 'en';
    if (!window.i18n) {
      language.value = Array.from(language.options).some(option => option.value === languageCode())
        ? languageCode() : 'en';
      language.addEventListener('change', () => localStorage.setItem('app_lang', language.value));
    }

    const updateIdentity = () => {
      const lang = languageCode();
      const localizedName = lang === 'mr' ? user.fullNameMr : lang === 'hi' ? user.fullNameHi : '';
      account.querySelector('#current-user-name').textContent = localizedName || user.fullName || user.username || '';
      const role = this.getRoleDisplayName(user, lang);
      account.querySelector('#current-user-role').textContent = role;
      account.querySelector('.account-panel-role').textContent = role;
      const username = account.querySelector('.account-username');
      if (username) username.textContent = user.username || '—';
    };
    updateIdentity();
    window.addEventListener('languageChanged', updateIdentity);
    const trigger = account.querySelector('.account-trigger');
    trigger.setAttribute('aria-label', this.t('settings', 'Account settings'));
    window.addEventListener('languageChanged', () => {
      trigger.setAttribute('aria-label', this.t('settings', 'Account settings'));
    });
    document.addEventListener('click', event => {
      if (!account.contains(event.target)) account.open = false;
    });
    account.addEventListener('keydown', event => {
      if (event.key === 'Escape' && account.open) {
        event.stopPropagation();
        account.open = false;
        trigger.focus();
      }
    });
  },

  initPortalNotifications(user, account, isMemberPortal) {
    const client = window.api;
    if (!client) return;

    const bell = document.createElement('details');
    bell.className = 'account-control notification-control';
    bell.innerHTML = `
      <summary class="account-trigger notification-trigger" aria-label="Notifications">
        <i class="bi bi-bell" aria-hidden="true"></i>
        <span class="notification-count" aria-hidden="true" hidden></span>
      </summary>
      <div class="account-panel notification-panel">
        <strong data-i18n="notifications">Notifications</strong>
        <div class="notification-list" aria-live="polite"></div>
        ${isMemberPortal ? '<a class="account-link" href="/user/notifications.html" data-i18n="viewAllNotifications">View all notifications</a>' : ''}
      </div>
    `;
    account.before(bell);
    const trigger = bell.querySelector('summary');
    const badge = bell.querySelector('.notification-count');
    const preview = bell.querySelector('.notification-list');
    const history = document.getElementById('notifications-list');
    const token = client.getToken();
    const key = 'bachatgat.notifications.seen:' + [user.groupId, user.userId || user.id || user.username].join(':');
    const pollInterval = 60_000;
    const previewLimit = 5;
    let seen = new Set();
    let notices = null;
    let loadFailed = false;
    let lastChecked = 0;
    let pending;

    const restoreSeen = () => {
      try {
        const stored = JSON.parse(localStorage.getItem(key) || '[]');
        if (Array.isArray(stored)) seen = new Set(stored);
      } catch {
        // Leave the current tab usable when local storage is unavailable.
      }
    };

    const markSeen = displayed => {
      const retained = new Set(notices.filter(notice => seen.has(notice.id)).map(notice => notice.id));
      displayed.forEach(notice => retained.add(notice.id));
      if (retained.size === seen.size && [...retained].every(id => seen.has(id))) return;
      seen = retained;
      try {
        localStorage.setItem(key, JSON.stringify([...seen]));
      } catch {
        // Seen state still applies for this tab.
      }
    };

    const updateBadge = () => {
      const count = notices?.filter(notice => !notice.read && !seen.has(notice.id)).length || 0;
      badge.hidden = count === 0;
      badge.textContent = count > 9 ? '9+' : String(count);
      const label = this.t('notifications', 'Notifications');
      trigger.setAttribute('aria-label', count ? `${label} (${count})` : label);
    };

    const render = () => {
      const recent = isMemberPortal ? notices?.slice(0, previewLimit) : notices;
      if (notices && history) markSeen(notices);
      else if (recent && bell.open) markSeen(recent);
      updateBadge();
      if (bell.open) this.renderMemberNotifications(preview, recent, loadFailed);
      if (history) this.renderMemberNotifications(history, notices, loadFailed);
    };

    const refresh = () => {
      if (pending || document.hidden || client.getToken() !== token || Date.now() - lastChecked < pollInterval) return;
      lastChecked = Date.now();
      pending = client.getMyNotifications()
        .then(result => {
          if (client.getToken() !== token) return;
          loadFailed = false;
          notices = Array.isArray(result) ? result : [];
          render();
        })
        .catch(() => {
          if (client.getToken() !== token || notices) return;
          loadFailed = true;
          render();
        })
        .finally(() => { pending = null; });
    };

    restoreSeen();
    updateBadge();
    if (history) this.renderMemberNotifications(history);
    bell.addEventListener('toggle', () => {
      if (!bell.open) return;
      account.open = false;
      render();
      refresh();
    });
    account.addEventListener('toggle', () => {
      if (account.open) bell.open = false;
    });
    document.addEventListener('click', event => {
      if (!bell.contains(event.target)) bell.open = false;
    });
    bell.addEventListener('keydown', event => {
      if (event.key === 'Escape' && bell.open) {
        event.stopPropagation();
        bell.open = false;
        trigger.focus();
      }
    });
    window.addEventListener('storage', event => {
      if (event.key !== key) return;
      restoreSeen();
      updateBadge();
    });
    window.addEventListener('languageChanged', updateBadge);
    const timer = setInterval(refresh, pollInterval);
    document.addEventListener('visibilitychange', refresh);
    window.addEventListener('pagehide', event => { if (!event.persisted) clearInterval(timer); });
    refresh();
  },

  renderMemberNotifications(container, notices, failed = false) {
    container.replaceChildren();
    if (!notices?.length) {
      const message = document.createElement('p');
      message.className = 'notification-message';
      message.textContent = failed
        ? this.t('notificationsUnavailable', 'Notifications are unavailable. Please try again shortly.')
        : notices
          ? this.t('notificationsEmpty', 'You have no notifications.')
          : this.t('notificationsLoading', 'Loading notifications…');
      container.append(message);
      return;
    }

    const rows = document.createDocumentFragment();
    notices.forEach(notice => {
      const row = document.createElement('article');
      row.className = 'notification-item';
      const heading = document.createElement('strong');
      heading.textContent = notice.title || this.t('notifications', 'Notifications');
      const date = document.createElement('small');
      date.textContent = this.formatDateTime(notice.createdAt);
      const message = document.createElement('p');
      message.textContent = notice.message || '';
      row.append(heading, date, message);
      rows.append(row);
    });
    container.append(rows);
  },

  initUsernameForm() {
    const form = document.getElementById('form-user-username');
    if (!form || !Auth.isAuthenticated()) return;

    form.querySelector('[data-current-username]').textContent = Auth.getUser().username || '—';
    form.addEventListener('submit', async event => {
      event.preventDefault();
      const next = form.elements.newUsername.value.trim();
      const confirmation = form.elements.confirmUsername.value.trim();
      if (next !== confirmation) {
        this.showToast('Usernames do not match', 'warning');
        return;
      }

      const submit = form.querySelector('button[type="submit"]');
      submit.disabled = true;
      try {
        await api.changeUsername(next, confirmation);
        await Auth.logout();
      } catch (error) {
        this.showToast('Failed to change username: ' + error.message, 'danger');
        submit.disabled = false;
      }
    });
  },

  initSidebar() {
    const toggle = document.getElementById('sidebar-toggle');
    const sidebar = document.querySelector('.app-sidebar');
    if (!toggle || !sidebar) return;

    const narrow = window.matchMedia('(max-width: 1024px)');
    const backdrop = document.createElement('div');
    backdrop.className = 'sidebar-backdrop';
    document.body.appendChild(backdrop);
    sidebar.id ||= 'app-navigation';
    toggle.type = 'button';
    toggle.setAttribute('aria-controls', sidebar.id);
    toggle.setAttribute('aria-label', 'Toggle navigation');

    const reports = sidebar.querySelector('a[href="/admin/reports.html"]');
    if (reports && Auth.isPresident() && !Auth.isSuperAdmin() && !sidebar.querySelector('a[href="/admin/rules.html"]')) {
      const item = document.createElement('li');
      item.innerHTML = '<a href="/admin/rules.html" class="menu-item"><i class="bi bi-shield-check menu-icon" aria-hidden="true"></i><span>Group Rules / गटाचे नियम</span></a>';
      reports.closest('li').after(item);
    }
    const links = sidebar.querySelectorAll('a.menu-item');
    const updateLabels = () => {
      links.forEach(link => {
        const label = link.textContent.trim();
        if (label) link.title = label;
        if (link.classList.contains('active')) link.setAttribute('aria-current', 'page');
      });
    };
    updateLabels();
    window.addEventListener('languageChanged', updateLabels);

    document.body.classList.toggle('sidebar-collapsed', localStorage.getItem('sidebar-collapsed') === 'true');
    const setDrawer = open => {
      sidebar.classList.toggle('show', open);
      backdrop.classList.toggle('show', open);
      sidebar.inert = narrow.matches && !open;
      toggle.setAttribute('aria-expanded', String(narrow.matches ? open : !document.body.classList.contains('sidebar-collapsed')));
    };
    const closeDrawer = () => {
      if (!sidebar.classList.contains('show')) return;
      setDrawer(false);
      toggle.focus();
    };

    setDrawer(false);
    toggle.addEventListener('click', () => {
      if (narrow.matches) {
        const open = !sidebar.classList.contains('show');
        setDrawer(open);
        if (open) (sidebar.querySelector('[aria-current="page"]') || links[0])?.focus();
      } else {
        const collapsed = document.body.classList.toggle('sidebar-collapsed');
        localStorage.setItem('sidebar-collapsed', String(collapsed));
        toggle.setAttribute('aria-expanded', String(!collapsed));
      }
    });
    backdrop.addEventListener('click', closeDrawer);
    sidebar.addEventListener('click', event => {
      if (event.target.closest('a')) closeDrawer();
    });
    document.addEventListener('keydown', event => {
      if (event.key === 'Escape') closeDrawer();
    });
    narrow.addEventListener('change', () => setDrawer(false));
  },

  /**
   * Adds a compact mobile shortcut bar while keeping the desktop sidebar as
   * the full navigation source.
   */
  initMobileBottomNav() {
    if (/\/(login\.html)?$/.test(window.location.pathname)) return;
    if (document.querySelector('.mobile-bottom-nav')) return;
    const path = window.location.pathname;
    const isForeclosure = path === '/loan-foreclosure.html';
    const isAdmin = path.startsWith('/admin/') || (isForeclosure
      && new URLSearchParams(window.location.search).get('view') !== 'member' && Auth.isAdmin());
    const currentUser = window.Auth?.getUser?.() || {};
    const isSuperAdmin = String(currentUser.role || '').toUpperCase() === 'SUPER_ADMIN';
    const items = isAdmin
      ? (isSuperAdmin ? [
          ['/admin/super-dashboard.html', 'bi-grid-1x2-fill', 'Dashboard'],
          ['/admin/groups.html', 'bi-buildings-fill', 'Groups'],
          ['/admin/admins.html', 'bi-person-badge-fill', 'Presidents']
        ] : [
          ['/admin/dashboard.html', 'bi-grid-1x2-fill', 'Dashboard'],
          ['/admin/collections.html', 'bi-wallet2', 'Collections'],
          ['/admin/reports.html', 'bi-bar-chart-fill', 'Reports']
        ])
      : [
          ['/user/dashboard.html', 'bi-grid-1x2-fill', 'Home'],
          ['/user/savings.html', 'bi-piggy-bank-fill', 'Savings'],
          ['/user/reports.html', 'bi-bar-chart-fill', 'Reports']
        ];

    const nav = document.createElement('nav');
    nav.className = 'mobile-bottom-nav';
    nav.setAttribute('aria-label', 'Mobile navigation');
    nav.innerHTML = `
      <ul class="mobile-nav-items">
        ${items.map(([href, icon, label]) => `
          <li><a class="mobile-nav-link${path.endsWith(href.split('/').pop()) ? ' active' : ''}" href="${href}">
            <i class="bi ${icon}" aria-hidden="true"></i><span>${label}</span>
          </a></li>`).join('')}
        <li><button type="button" class="mobile-nav-link mobile-nav-more" aria-label="Open more navigation">
          <i class="bi bi-three-dots" aria-hidden="true"></i><span>More</span>
        </button></li>
        <li><button type="button" class="mobile-nav-link mobile-nav-logout" aria-label="Log out">
          <i class="bi bi-box-arrow-right" aria-hidden="true"></i><span>Logout</span>
        </button></li>
      </ul>`;
    document.body.appendChild(nav);

    const sidebarToggle = document.getElementById('sidebar-toggle');
    const moreButton = nav.querySelector('.mobile-nav-more');
    if (sidebarToggle && moreButton) {
      moreButton.addEventListener('click', () => sidebarToggle.click());
    } else if (isForeclosure && moreButton) {
      const more = document.createElement('details');
      more.className = 'foreclosure-nav-more';
      const loans = isAdmin ? '/admin/loans.html' : '/user/loan.html';
      const transactions = isAdmin ? '/admin/transactions.html' : '/user/transactions.html';
      more.innerHTML = `<summary class="mobile-nav-link">
        <i class="bi bi-three-dots" aria-hidden="true"></i><span>More</span>
      </summary><div class="foreclosure-nav-links">
        <a href="${loans}">Loans</a><a href="${transactions}">Transactions</a>
      </div>`;
      moreButton.replaceWith(more);
      document.addEventListener('click', event => {
        if (!more.contains(event.target)) more.open = false;
      });
      more.addEventListener('keydown', event => {
        if (event.key === 'Escape' && more.open) {
          more.open = false;
          more.querySelector('summary').focus();
        }
      });
    }
    const logoutButton = nav.querySelector('.mobile-nav-logout');
    if (logoutButton) {
      logoutButton.addEventListener('click', () => Auth.logout());
    }
  },

  exportTable(table, title, format) {
    const rows = Array.from(table?.rows || []).filter(row => row.cells.length > 1);
    if (rows.length <= (table?.tHead?.rows.length || 0)) {
      this.showToast('No records to export.', 'warning');
      return;
    }
    const readCell = cell => cell.textContent.trim().replace(/\s+/g, ' ');
    if (format === 'pdf') {
      const report = window.open('', '_blank');
      if (!report) {
        this.showToast('Allow pop-ups to open the PDF print view.', 'warning');
        return;
      }
      report.opener = null;
      const doc = report.document;
      doc.title = title;
      doc.documentElement.lang = document.documentElement.lang || 'en';
      const style = doc.createElement('style');
      style.textContent = `
        @page { size: landscape; margin: 12mm; }
        body { font: 12px system-ui, sans-serif; color: #172333; }
        table { width: 100%; border-collapse: collapse; }
        thead { display: table-header-group; }
        tr { break-inside: avoid; }
        th, td { padding: 5px 7px; border: 1px solid #bbb; text-align: left; overflow-wrap: anywhere; }
        th { background: #eff4f9; }
        @media print { button { display: none; } }
      `;
      doc.head.append(style);
      const heading = doc.createElement('h1');
      heading.textContent = title;
      const printButton = doc.createElement('button');
      printButton.type = 'button';
      printButton.textContent = 'Print / Save as PDF';
      printButton.onclick = () => report.print();
      const output = doc.createElement('table');
      const header = output.createTHead();
      const body = output.createTBody();
      for (const row of rows) {
        const printedRow = (row.parentElement.tagName === 'THEAD' ? header : body).insertRow();
        for (const cell of row.cells) {
          const printedCell = doc.createElement(cell.tagName.toLowerCase());
          printedCell.textContent = readCell(cell);
          printedRow.append(printedCell);
        }
      }
      doc.body.append(printButton, heading, output);
      report.focus();
      report.requestAnimationFrame(() => report.print());
      return;
    }

    const csv = rows.map(row => Array.from(row.cells, cell => {
      const value = readCell(cell);
      const safe = /^[=+@-]/.test(value) ? "'" + value : value;
      return '"' + safe.replaceAll('"', '""') + '"';
    }).join(',')).join('\r\n');
    const url = URL.createObjectURL(new Blob(['\uFEFF', csv], {type: 'text/csv;charset=utf-8'}));
    const link = document.createElement('a');
    link.href = url;
    link.download = title.toLowerCase().replace(/[^a-z0-9]+/g, '-') + '.csv';
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  },

  renderFinancialSummary(body, rows) {
    const summary = body.closest('table').previousElementSibling;
    const fragment = document.createDocumentFragment();
    const chips = document.createDocumentFragment();
    for (const [label, amount] of rows) {
      const value = this.formatIndianCurrency(amount || 0);
      const row = document.createElement('tr');
      row.insertCell().textContent = label;
      row.insertCell().textContent = value;
      fragment.append(row);

      const chip = document.createElement('div');
      chip.className = 'ui-chip summary-chip';
      const term = document.createElement('dt');
      const description = document.createElement('dd');
      term.textContent = label;
      description.textContent = value;
      chip.append(term, description);
      chips.append(chip);
    }
    body.replaceChildren(fragment);
    summary.replaceChildren(chips);
  },

  initResponsiveTables() {
    const selector = 'table.data-table, .content-card table, .card-box table, .printable-sheet table';
    const markTable = table => {
      if (table.closest('.guide-content')) return;
      table.classList.add('mobile-card-table');
      const cards = table.classList.contains('portal-records');
      const headers = Array.from(table.querySelectorAll('thead th'), th => th.textContent.trim());
      table.querySelectorAll('tbody tr').forEach(row => {
        Array.from(row.cells).forEach((cell, index) => {
          if (cell.tagName !== 'TD' || cell.hasAttribute('colspan') || !headers[index]) return;
          if (cards) {
            cell.dataset.label = headers[index];
            if (!cell.querySelector(':scope > .record-value')) {
              const value = document.createElement('div');
              value.className = 'record-value';
              value.append(...cell.childNodes);
              cell.appendChild(value);
            }
          } else if (!cell.dataset.label) {
            cell.dataset.label = headers[index];
          }
        });
      });
    };
    document.querySelectorAll(selector).forEach(markTable);
    const observer = new MutationObserver(changes => {
      const tables = new Set();
      changes.forEach(({ target, addedNodes }) => {
        const table = target.closest?.(selector);
        if (table) tables.add(table);
        addedNodes.forEach(node => {
          if (node.matches?.(selector)) tables.add(node);
          node.querySelectorAll?.(selector).forEach(addedTable => tables.add(addedTable));
        });
      });
      tables.forEach(markTable);
    });
    observer.observe(document.body, { childList: true, subtree: true });
    window.addEventListener('languageChanged', () => {
      document.querySelectorAll('table.portal-records').forEach(markTable);
    });
  },

  /**
   * Exports each supplied HTML table as its own UTF-8 XLSX workbook.
   * CSV is intentionally not used here because CSV has no sheet/tab concept.
   */
  async downloadTableWorkbooks(tables, filePrefix = 'bachatgat-table') {
    const list = (tables || []).filter(Boolean);
    if (!list.length) throw new Error('No table data to export.');
    if (!window.XLSX) {
      await new Promise((resolve, reject) => {
        const script = document.createElement('script');
        script.src = 'https://cdn.jsdelivr.net/npm/xlsx@0.18.5/dist/xlsx.full.min.js';
        script.onload = resolve;
        script.onerror = () => reject(new Error('Excel export library could not be loaded.'));
        document.head.appendChild(script);
      });
    }
    const date = new Date().toISOString().slice(0, 10);
    list.forEach((table, index) => {
      const sheet = XLSX.utils.table_to_sheet(table, { raw: false });
      const book = XLSX.utils.book_new();
      const title = (table.getAttribute('data-export-name') || `Table-${index + 1}`).slice(0, 31);
      XLSX.utils.book_append_sheet(book, sheet, title);
      XLSX.writeFile(book, `${filePrefix}-${title.replace(/[^a-z0-9_-]+/gi, '_')}-${date}.xlsx`);
    });
  },

  /**
   * Exports all supplied HTML tables into one workbook with one worksheet per table.
   */
  async downloadTablesWorkbook(tables, fileName = 'BachatGat_Reports.xlsx') {
    const list = (tables || []).filter(Boolean);
    if (!list.length) throw new Error('No table data to export.');
    if (!window.XLSX) {
      await new Promise((resolve, reject) => {
        const script = document.createElement('script');
        script.src = 'https://cdn.jsdelivr.net/npm/xlsx@0.18.5/dist/xlsx.full.min.js';
        script.onload = resolve;
        script.onerror = () => reject(new Error('Excel export library could not be loaded.'));
        document.head.appendChild(script);
      });
    }

    const book = XLSX.utils.book_new();
    const usedNames = new Set();
    list.forEach((table, index) => {
      const sheet = XLSX.utils.table_to_sheet(table, { raw: false });
      const requestedName = table.getAttribute('data-export-name') || `Report-${index + 1}`;
      let name = requestedName.replace(/[\\/?*:[\]]/g, ' ').trim().slice(0, 31) || `Report-${index + 1}`;
      let suffix = 2;
      while (usedNames.has(name)) {
        const base = name.slice(0, 27);
        name = `${base}-${suffix++}`.slice(0, 31);
      }
      usedNames.add(name);
      XLSX.utils.book_append_sheet(book, sheet, name);
    });

    XLSX.writeFile(book, fileName);
  }
};

// Give dynamically rendered controls a usable accessible name when a page
// cannot provide a visible label. Explicit aria-labels and visible text always
// take precedence over this fallback.
function applyAccessibilityFallbacks() {
  const humanize = (value) => String(value || '')
    .replace(/[-_]+/g, ' ')
    .replace(/\b\w/g, (letter) => letter.toUpperCase())
    .trim();

  document.querySelectorAll('button').forEach((button) => {
    if (button.getAttribute('aria-label') || button.textContent.trim() || button.title) return;
    const label = humanize(button.id || button.className.split(' ')[0]);
    if (label) button.setAttribute('aria-label', label);
  });

  document.querySelectorAll('select').forEach((select) => {
    if (select.getAttribute('aria-label') || select.labels?.length) return;
    const label = humanize(select.id || select.className.split(' ')[0] || 'Selection');
    if (label) select.setAttribute('aria-label', label);
  });
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', applyAccessibilityFallbacks, { once: true });
} else {
  applyAccessibilityFallbacks();
}

window.Common = Common;
window.escapeHtml = Common.escapeHtml;

window.togglePasswordVisibility = function(inputId, btn) {
  const input = document.getElementById(inputId);
  if (!input) return;
  const icon = btn ? btn.querySelector('i') : null;
  if (input.type === 'password') {
    input.type = 'text';
    if (icon) {
      icon.className = 'bi bi-eye-slash';
    }
  } else {
    input.type = 'password';
    if (icon) {
      icon.className = 'bi bi-eye';
    }
  }
};

document.addEventListener('DOMContentLoaded', () => {
  Common.initShell();
});
