# API source companion

[Return to the walkthrough](API-WALKTHROUGH.md)

These source blocks come from checkout commit `bc913bb`. Each link opens the original file. Where a file contains other features, the blocks show the relevant methods. Use the walkthrough for the execution order and explanation.


## Shared browser client and error handling

[api.js lines 189–326](../src/main/resources/static/js/api.js#L189)

```javascript
  setToken(token) {
    if (token === this.getToken()) return;
    void clearApiCache();
    if (token) localStorage.setItem('token', token);
    else localStorage.removeItem('token');
  }

  getToken() {
    return localStorage.getItem('token');
  }

  async request(endpoint, options = {}) {
    const url = endpoint.startsWith('http') ? endpoint : API_BASE + endpoint;
    const { displayCache, onSnapshot, ...fetchOptions } = options;
    const method = (options.method || 'GET').toUpperCase();
    const token = this.getToken();
    const relative = url.startsWith('/api/');
    const auth = /^\/auth\/(?:login|member-login|member-first-login-setup|change-password)$/.test(endpoint);
    const scope = relative && method === 'GET' && cacheScope(token, displayCache, url);
    const sameSession = () => this.getToken() === token && (!scope
      || (localStorage.getItem(cacheSessionKey) === scope.session && scope.expires > Date.now()));
    const isCurrent = () => sameSession() && (!scope
      || cacheRevision(displayCache.family, scope.group) === scope.revision);
    const stored = scope ? await readApiCache(scope.key) : null;
    // An identical GET can finish while this caller is waiting on IndexedDB.
    const cached = scope ? (memoryCache.get(scope.key) || stored) : null;
    const age = cached ? Date.now() - cached.savedAt : Infinity;
    const usable = cached && isCurrent() && cached.revision === scope.revision && cached.expires > Date.now()
      && age >= 0 && age <= displayCache.maxAge;
    const deliver = (record, state) => {
      onSnapshot?.(record.data, { state, savedAt: record.savedAt });
      return record.data;
    };
    if (usable && (age <= displayCache.ttl || !navigator.onLine)) {
      return deliver(cached, navigator.onLine ? 'cached' : 'offline');
    }
    if (usable && onSnapshot) deliver(cached, 'refreshing');

    const headers = { Accept: 'application/json', ...fetchOptions.headers };
    if (token && relative && !auth) headers.Authorization = 'Bearer ' + token;
    if (fetchOptions.body && !(fetchOptions.body instanceof FormData)) {
      headers['Content-Type'] = 'application/json';
      fetchOptions.body = JSON.stringify(fetchOptions.body);
    }
    const canShare = relative && method === 'GET' && Object.keys(fetchOptions).every(key => key === 'method');
    const readKey = canShare ? JSON.stringify([token, cacheRevision('reads'), url]) : null;
    let pending = readKey && inFlightReads.get(readKey);
    if (!pending) {
      pending = this.fetchResult(url, { ...fetchOptions, headers }, token, auth);
      if (readKey) {
        inFlightReads.set(readKey, pending);
        const remove = () => { if (inFlightReads.get(readKey) === pending) inFlightReads.delete(readKey); };
        pending.then(remove, remove);
      }
    }
    try {
      const result = await pending;
      if (method !== 'GET' && relative) invalidateApiReads(endpoint, token);
      if (method === 'GET' && !sameSession()) throw new Error('Session changed. Reload the page to continue.');
      if (method === 'GET' && !isCurrent()) return this.request(endpoint, options);
      const savedAt = Date.now();
      if (scope) void writeApiCache({ ...scope, savedAt,
        expires: Math.min(savedAt + displayCache.maxAge, scope.expires), data: result }, isCurrent);
      return deliver({ data: result, savedAt }, 'network');
    } catch (err) {
      if (usable && isCurrent() && cached.expires > Date.now()
          && (err.network === true || err.status >= 500)) {
        return deliver(cached, navigator.onLine ? 'stale' : 'offline');
      }
      throw err;
    }
  }

  async fetchResult(url, requestOptions, token, auth) {
    let response;
    try {
      response = await fetch(url, requestOptions);
    } catch (cause) {
      if (cause.name === 'AbortError') throw cause;
      throw Object.assign(new Error('Could not connect to the server.', { cause }), { network: true });
    }
    const data = await response.json().catch(() => null);
    if (response.status === 401 && !auth && this.getToken() === token) {
      this.setToken(null);
      localStorage.removeItem('user');
      if (!window.location.pathname.includes('login.html')) window.location.href = '/login.html?expired=true';
    }
    if (response.status === 403 && this.getToken() === token) {
      void clearApiCache();
      const message = data?.message || window.Common?.t('apiAccessDenied',
        'Access denied: You do not have permission to view or execute this action.');
      if (window.Common?.showToast) window.Common.showToast(message, 'danger');
      else alert(message || 'Access denied.');
    }
    if (!response.ok || !data || data.success === false) {
      const message = data?.message || data?.error?.message;
      throw Object.assign(new Error(message || (response.status === 401
        ? (auth ? 'Invalid credentials. Please check your username, email, or password.' : 'Session expired. Please log in again.')
        : 'Server error (' + response.status + ')')), {
        status: response.status, details: data?.data || null, code: data?.data?.code || null
      });
    }
    return data.data !== undefined ? data.data : data;
  }


  // ==========================================
  // AUTHENTICATION APIs
  // ==========================================
  login(username, password, groupId = null, memberId = null) {
    const body = { username, password };
    if (groupId) body.groupId = groupId;
    if (memberId) body.memberId = memberId;
    return this.request('/auth/login', {
      method: 'POST',
      body
    });
  }

  memberLogin(groupId, memberId, password) {
    return this.request('/auth/login', {
      method: 'POST',
      body: { groupId, memberId, password }
    });
  }

  getPublicGroups() {
    return this.request('/auth/groups');
  }

  searchPublicGroups(query) {
    return this.request(`/auth/groups/search?q=${encodeURIComponent(query)}`);
  }

  getPublicGroupMembers(groupId) {
    return this.request(`/auth/groups/${encodeURIComponent(groupId)}/members`);
  }

```

[api.js lines 362–368](../src/main/resources/static/js/api.js#L362)

```javascript
  getUserDashboard(onSnapshot) {
    return this.request('/me/dashboard', { displayCache: onSnapshot && cachePolicy('userDashboard'), onSnapshot });
  }

  getMySavings() {
    return this.request('/me/savings');
  }
```

[api.js lines 431–433](../src/main/resources/static/js/api.js#L431)

```javascript
  getMyStatement() {
    return this.request('/me/statement');
  }
```


## Browser session storage

[auth.js lines 5–31](../src/main/resources/static/js/auth.js#L5)

```javascript
const Auth = {
  getUser() {
    const raw = localStorage.getItem('user');
    try {
      return raw ? JSON.parse(raw) : null;
    } catch (e) {
      return null;
    }
  },

  setUser(user) {
    const previous = this.getUser();
    const scope = value => value && JSON.stringify([
      value.id || value.userId || value.memberId || value.username,
      value.groupId, value.role, value.designation
    ]);
    if (scope(previous) !== scope(user) && typeof clearApiCache === 'function') void clearApiCache();
    if (user) {
      localStorage.setItem('user', JSON.stringify(user));
    } else {
      localStorage.removeItem('user');
    }
  },

  isAuthenticated() {
    return !!localStorage.getItem('token') && !!this.getUser();
  },
```


## Login form submit, member picker and redirect

[login.html lines 369–413](../src/main/resources/static/login.html#L369)

```javascript
      personSelect.addEventListener('change', (e) => {
        const selectedVal = e.target.value;
        const selectedOpt = personSelect.options[personSelect.selectedIndex];
        if (!selectedVal) {
          document.getElementById('selected-person-info').style.display = 'none';
          document.getElementById('login-username').value = '';
          return;
        }

        const username = selectedOpt.getAttribute('data-username') || selectedVal;
        const role = (selectedOpt.getAttribute('data-role') || 'MEMBER').toUpperCase();
        const roleTitle = selectedOpt.getAttribute('data-roletitle') || role;

        document.getElementById('login-username').value = username;

        // Show role badge
        const badge = document.getElementById('person-role-badge');
        badge.className = 'role-badge-pill';
        badge.style.background = '';
        badge.style.color = '';
        if (role === 'SUPER_ADMIN') {
          badge.classList.add('role-badge-president');
          badge.style.background = '#4338ca';
          badge.style.color = '#ffffff';
          badge.innerHTML = `<i class="bi bi-shield-fill-check"></i> ${roleTitle}`;
        } else if (role === 'PRESIDENT') {
          badge.classList.add('role-badge-president');
          badge.innerHTML = `<i class="bi bi-award-fill"></i> ${roleTitle}`;
        } else if (role === 'SECRETARY') {
          badge.classList.add('role-badge-secretary');
          badge.innerHTML = `<i class="bi bi-file-earmark-text-fill"></i> ${roleTitle}`;
        } else if (role === 'TREASURER') {
          badge.classList.add('role-badge-treasurer');
          badge.innerHTML = `<i class="bi bi-cash-stack"></i> ${roleTitle}`;
        } else {
          badge.classList.add('role-badge-member');
          badge.innerHTML = `<i class="bi bi-person-fill"></i> ${roleTitle}`;
        }
        document.getElementById('selected-person-info').style.display = 'block';

        // Set focus to password field
        const pwdInput = document.getElementById('login-password');
        if (pwdInput) pwdInput.focus();
      });

```

[login.html lines 425–475](../src/main/resources/static/login.html#L425)

```javascript
      const form = document.getElementById('form-common-login');
      form.addEventListener('submit', async (e) => {
        e.preventDefault();
        const username = document.getElementById('login-username').value.trim();
        const password = document.getElementById('login-password').value;
        const groupSelect = document.getElementById('login-group-select');
        const groupId = groupSelect ? groupSelect.value : null;
        const personSelect = document.getElementById('login-person-select');
        const isSuper = username.toLowerCase() === 'superadmin';
        const memberId = (!isDirectMode && !isSuper && personSelect && personSelect.value !== 'superadmin') ? personSelect.value : null;
        const cleanGroupId = (isDirectMode || isSuper || groupId === '__DIRECT__' || groupId === '__SUPER_ADMIN__') ? null : (groupId || null);
        const btn = document.getElementById('btn-login-submit');

  if (!isDirectMode && !isSuper && !cleanGroupId) {
    showAlert('Please choose your Bachat Gat before logging in.', 'warning');
    const groupSearch = document.getElementById('login-group-search');
    if (groupSearch) groupSearch.focus();
    return;
  }

        if (!username) {
          showAlert('Please select your name or enter username.', 'warning');
          document.getElementById('login-username').focus();
          return;
        }

        if (!password) {
          showAlert('Please enter your password.', 'warning');
          document.getElementById('login-password').focus();
          return;
        }

        btn.disabled = true;
        btn.innerHTML = '<span class="spinner-border spinner-border-sm"></span> Signing In...';
        hideAlert();

        try {
          const res = await api.login(
            username,
            password,
            cleanGroupId,
            memberId
          );
          handleLoginSuccess(res);
        } catch (err) {
          showAlert(err.message || 'Login failed. Please check your credentials.', 'danger');
        } finally {
          btn.disabled = false;
          btn.innerHTML = '<i class="bi bi-box-arrow-in-right"></i> <span data-i18n="login">Login to Portal</span>';
        }
      });
```

[login.html lines 587–658](../src/main/resources/static/login.html#L587)

```javascript
    async function loadGroupMembers(groupId) {
      const personSelect = document.getElementById('login-person-select');
      const countBadge = document.getElementById('member-count-badge');
      if (!groupId || groupId === '__DIRECT__' || groupId === '__SUPER_ADMIN__') {
        personSelect.innerHTML = '<option value="">← Please choose Bachat Gat first</option>';
        personSelect.disabled = true;
        countBadge.style.display = 'none';
        return;
      }

      personSelect.disabled = true;
      personSelect.innerHTML = '<option value="">Loading members & office bearers...</option>';

      try {
        if (!groupMembersMap[groupId]) {
          groupMembersMap[groupId] = await api.getPublicGroupMembers(groupId);
        }
        renderPersonOptions(groupMembersMap[groupId]);
      } catch (err) {
        console.error('Failed to load group members:', err);
        personSelect.innerHTML = '<option value="">Failed to load members</option>';
      }
    }

    function renderPersonOptions(members) {
      const personSelect = document.getElementById('login-person-select');
      const countBadge = document.getElementById('member-count-badge');
      const curVal = personSelect.value;
      const lang = localStorage.getItem('app_lang') || 'en';

      personSelect.innerHTML = '<option value="">-- Select Your Name & Role --</option>';

      // Role translations
      const roleLabels = {
        en: { PRESIDENT: 'President', SECRETARY: 'Secretary', TREASURER: 'Treasurer', MEMBER: 'Member' },
        mr: { PRESIDENT: 'अध्यक्ष', SECRETARY: 'सचिव', TREASURER: 'खजिनदार', MEMBER: 'सदस्य' },
        hi: { PRESIDENT: 'अध्यक्ष', SECRETARY: 'सचिव', TREASURER: 'कोषाध्यक्ष', MEMBER: 'सदस्य' }
      };
      const curLabels = roleLabels[lang] || roleLabels.en;

      // One common list for President, Secretary, Treasurer and Members.
      // The role is display-only; the backend remains the authority.
      (members || []).forEach(m => personSelect.appendChild(createPersonOption(m, lang, curLabels)));

      personSelect.disabled = false;
      countBadge.textContent = `${members.length} persons`;
      countBadge.style.display = 'inline';

      if (curVal) {
        personSelect.value = curVal;
        personSelect.dispatchEvent(new Event('change'));
      }
    }

    function createPersonOption(m, lang, labels) {
      let name = m.fullName;
      if (lang === 'mr' && m.fullNameMr) name = m.fullNameMr;
      else if (lang === 'hi' && m.fullNameHi) name = m.fullNameHi;

      const role = (m.role || m.designation || 'MEMBER').toUpperCase();
      const roleTitle = labels[role] || role;

      const icon = role === 'PRESIDENT' ? '👑' : (role === 'SECRETARY' ? '📋' : (role === 'TREASURER' ? '💰' : '👤'));

      const opt = document.createElement('option');
      opt.value = m.memberId || m.id || m.username;
      opt.setAttribute('data-username', m.username || m.mobileNumber || m.memberId || '');
      opt.setAttribute('data-role', role);
      opt.setAttribute('data-roletitle', roleTitle);
      opt.textContent = `${icon} ${name} (${roleTitle})`;
      return opt;
    }
```

[login.html lines 723–754](../src/main/resources/static/login.html#L723)

```javascript
    function handleLoginSuccess(res) {
      api.setToken(res.token);
      Auth.setUser(res);

      if (res.firstLogin === true) {
        window.location.href = '/first-login.html';
        return;
      }

      routeByRole(res);
    }

    function routeByRole(user) {
      const role = ((user && user.role) || '').toUpperCase();
      const designation = ((user && user.designation) || '').toUpperCase();

      if (role === 'SUPER_ADMIN' || designation === 'SUPER_ADMIN') {
        window.location.href = '/admin/super-dashboard.html';
      } else if (
        role === 'PRESIDENT' ||
        role === 'SECRETARY' ||
        role === 'TREASURER' ||
        role === 'ADMIN' ||
        designation === 'PRESIDENT' ||
        designation === 'SECRETARY' ||
        designation === 'TREASURER'
      ) {
        window.location.href = '/admin/dashboard.html';
      } else {
        window.location.href = '/user/dashboard.html';
      }
    }
```


## API controller for member selection and login

[AuthController.java lines 11–21](../src/main/java/com/bachatgat/controller/AuthController.java#L11)

```java
import java.util.List;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }
```

[AuthController.java lines 38–48](../src/main/java/com/bachatgat/controller/AuthController.java#L38)

```java
    @GetMapping("/groups/{groupId}/members")
    public ResponseEntity<ApiResponse<List<MemberDropdownDTO>>> getPublicGroupMembers(@PathVariable String groupId) {
        List<MemberDropdownDTO> members = authService.getPublicGroupMembers(groupId);
        return ResponseEntity.ok(ApiResponse.ok(members));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<LoginResponse>> login(@Valid @RequestBody LoginRequest request) {
        LoginResponse response = authService.login(request);
        return ResponseEntity.ok(ApiResponse.ok("Login successful", response));
    }
```


## Member picker and login business logic

[AuthService.java lines 141–406](../src/main/java/com/bachatgat/service/AuthService.java#L141)

```java
    public List<MemberDropdownDTO> getPublicGroupMembers(String groupId) {
        List<MemberDropdownDTO> list = new ArrayList<>();
        Group group = groupRepository.findById(groupId).orElse(null);

        // 1. Include President / Group Admin user if not in members list
        if (group != null) {
            List<User> groupUsers = userRepository.findAll().stream()
                    .filter(u -> groupId.equals(u.getGroupId()))
                    .collect(Collectors.toList());

            User presidentUser = groupUsers.stream()
                    .filter(u -> "president".equalsIgnoreCase(u.getUsername()))
                    .findFirst()
                    .orElseGet(() -> groupUsers.stream()
                            .filter(u -> u.getRole() == Role.PRESIDENT || "PRESIDENT".equalsIgnoreCase(u.getDesignation()))
                            .findFirst().orElse(null));

            if (presidentUser != null) {
                MemberDropdownDTO presDto = new MemberDropdownDTO();
                presDto.setId(presidentUser.getId());
                presDto.setMemberId(presidentUser.getMemberId() != null ? presidentUser.getMemberId() : "PRESIDENT");
                presDto.setRegistrationId(group.getRegistrationId() != null ? group.getRegistrationId() : "PRES-01");
                presDto.setFullName(presidentUser.getFullName() != null ? presidentUser.getFullName() : group.getPresident());
                presDto.setFullNameMr(presidentUser.getFullNameMr() != null ? presidentUser.getFullNameMr() : group.getPresidentNameMr());
                presDto.setFullNameHi(presidentUser.getFullNameHi() != null ? presidentUser.getFullNameHi() : group.getPresidentNameHi());
                presDto.setMobileNumber(presidentUser.getMobileNumber() != null ? presidentUser.getMobileNumber() : group.getContactNumber());
                presDto.setHasLoginAccount(true);
                presDto.setRole("PRESIDENT");
                presDto.setDesignation("PRESIDENT");
                presDto.setUsername(presidentUser.getUsername());
                list.add(presDto);
            } else if (group.getPresident() != null && !group.getPresident().isBlank()) {
                MemberDropdownDTO presDto = new MemberDropdownDTO();
                presDto.setId("president-" + groupId);
                presDto.setMemberId("PRESIDENT");
                presDto.setFullName(group.getPresident());
                presDto.setFullNameMr(group.getPresidentNameMr() != null ? group.getPresidentNameMr() : group.getPresident());
                presDto.setFullNameHi(group.getPresidentNameHi() != null ? group.getPresidentNameHi() : group.getPresident());
                presDto.setMobileNumber(group.getContactNumber());
                presDto.setHasLoginAccount(true);
                presDto.setRole("PRESIDENT");
                presDto.setDesignation("PRESIDENT");
                presDto.setUsername("president");
                list.add(presDto);
            }
        }

        // 2. Add all active members of this group
        List<Member> members = dataService.getMembersByGroupId(groupId).stream()
                .filter(m -> m.getStatus() == MemberStatus.ACTIVE)
                .collect(Collectors.toList());

        for (Member m : members) {
            if (list.stream().anyMatch(d -> d.getFullName() != null && d.getFullName().equalsIgnoreCase(m.getFullName()))) {
                continue;
            }

            // Look for Secretary or Treasurer accounts first
            Optional<User> uOpt = userRepository.findAll().stream()
                    .filter(u -> groupId.equals(u.getGroupId())
                            && u.getRole() == Role.SECRETARY
                            && (m.getMemberId().equalsIgnoreCase(u.getMemberId()) || m.getFullName().equalsIgnoreCase(u.getFullName())))
                    .findFirst()
                    .or(() -> userRepository.findAll().stream()
                            .filter(u -> groupId.equals(u.getGroupId())
                                    && u.getRole() == Role.TREASURER
                                    && (m.getMemberId().equalsIgnoreCase(u.getMemberId()) || m.getFullName().equalsIgnoreCase(u.getFullName())))
                            .findFirst())
                    .or(() -> userRepository.findAll().stream()
                            .filter(u -> groupId.equals(u.getGroupId())
                                    && "member".equalsIgnoreCase(u.getUsername())
                                    && m.getMemberId().equalsIgnoreCase(u.getMemberId()))
                            .findFirst())
                    .or(() -> userRepository.findByMemberId(m.getMemberId()))
                    .or(() -> userRepository.findByUsername(m.getMobileNumber()))
                    .or(() -> (m.getLoginUsername() != null && !m.getLoginUsername().isBlank())
                            ? userRepository.findByUsername(m.getLoginUsername())
                            : Optional.empty());

            MemberDropdownDTO dto = new MemberDropdownDTO();
            dto.setId(m.getId());
            dto.setMemberId(m.getMemberId());
            dto.setRegistrationId(m.getRegistrationId());
            dto.setFullName(m.getFullName());
            dto.setFullNameMr(m.getFullNameMr() != null ? m.getFullNameMr() : m.getFullName());
            dto.setFullNameHi(m.getFullNameHi() != null ? m.getFullNameHi() : m.getFullName());
            dto.setMobileNumber(m.getMobileNumber());
            dto.setHasLoginAccount(m.isHasLoginAccount());

            if (uOpt.isPresent()) {
                User u = uOpt.get();
                dto.setRole(u.getRole() != null ? u.getRole().name() : "MEMBER");
                dto.setDesignation(u.getDesignation() != null ? u.getDesignation() : dto.getRole());
                dto.setUsername(u.getUsername());
            } else {
                if (group != null && group.getSecretary() != null && m.getFullName().contains(group.getSecretary())) {
                    dto.setRole("SECRETARY");
                    dto.setDesignation("SECRETARY");
                    dto.setUsername("secretary");
                } else if (group != null && group.getTreasurer() != null && m.getFullName().contains(group.getTreasurer())) {
                    dto.setRole("TREASURER");
                    dto.setDesignation("TREASURER");
                    dto.setUsername("treasurer");
                } else {
                    dto.setRole("MEMBER");
                    dto.setDesignation("MEMBER");
                    dto.setUsername(m.getLoginUsername() != null ? m.getLoginUsername() : m.getMobileNumber());
                }
            }
            list.add(dto);
        }

        // Sort: President (1), Secretary (2), Treasurer (3), Members (4)
        list.sort((a, b) -> {
            int scoreA = getRoleRank(a.getRole());
            int scoreB = getRoleRank(b.getRole());
            if (scoreA != scoreB) return Integer.compare(scoreA, scoreB);
            return (a.getFullName() != null ? a.getFullName() : "").compareToIgnoreCase(b.getFullName() != null ? b.getFullName() : "");
        });

        return list;
    }

    private int getRoleRank(String role) {
        if ("PRESIDENT".equalsIgnoreCase(role)) return 1;
        if ("SECRETARY".equalsIgnoreCase(role)) return 2;
        if ("TREASURER".equalsIgnoreCase(role)) return 3;
        return 4;
    }

    public LoginResponse login(LoginRequest request) {
        User user;

        if (request.getUsername() != null && !request.getUsername().isBlank()) {
            // Direct Username / Mobile / Email Login (Super Admin, President, or Direct User)
            String ident = request.getUsername().trim();
            List<User> candidates = userRepository.findByIdentifier(ident);
            if (candidates.isEmpty()) {
                throw new UnauthorizedException("Invalid username or password");
            }
            user = candidates.stream()
                    .filter(u -> passwordEncoder.matches(request.getPassword(), u.getPassword()))
                    .findFirst()
                    .orElse(candidates.get(0));
        } else if (request.getMemberId() != null && !request.getMemberId().isBlank()) {
            // Support Member Login via Group + Member Selection
            if (request.getGroupId() == null || request.getGroupId().isBlank()) {
                throw new UnauthorizedException("Please select your Bachat Gat before logging in.");
            }

            user = userRepository.findById(request.getMemberId())
                    .or(() -> userRepository.findByUsername(request.getMemberId()))
                    .orElse(null);

            if (user == null) {
                Member member = dataService.findMemberById(request.getMemberId())
                        .or(() -> dataService.findMemberByMemberId(request.getMemberId()))
                        .orElseThrow(() -> new UnauthorizedException("Member record not found"));

                if (request.getGroupId() != null && !request.getGroupId().isBlank()
                        && !member.getGroupId().equals(request.getGroupId())) {
                    throw new UnauthorizedException("Selected member does not belong to this Bachat Gat");
                }

                user = userRepository.findByMemberId(member.getMemberId())
                        .or(() -> userRepository.findByUsername(member.getMobileNumber()))
                        .or(() -> (member.getLoginUsername() != null && !member.getLoginUsername().isBlank())
                                ? userRepository.findByUsername(member.getLoginUsername())
                                : Optional.empty())
                        .orElseThrow(() -> new UnauthorizedException("Member login account has not been configured by the Group President. Please contact your administrator."));
            }
        } else {
            throw new UnauthorizedException("Please provide username or select a member.");
        }

        // Direct login is intentionally restricted to Super Admin. Every
        // group-level user must first choose the Bachat Gat and the person
        // selected in that group, so an account cannot be chosen ambiguously
        // when the same identifier exists in multiple groups.
        boolean directIdentifierLogin = request.getUsername() != null && !request.getUsername().isBlank();
        boolean superAdmin = user.getRole() == Role.SUPER_ADMIN;
        if (directIdentifierLogin && !superAdmin
                && (request.getGroupId() == null || request.getGroupId().isBlank()
                || request.getMemberId() == null || request.getMemberId().isBlank())) {
            throw new UnauthorizedException("Please choose your Bachat Gat and name before logging in.");
        }

        // The group is a server-side authorization boundary. Even when the
        // client sends a username, never authenticate that account for a
        // different group supplied in the request.
        if (request.getGroupId() != null && !request.getGroupId().isBlank()
                && !request.getGroupId().equals(user.getGroupId())) {
            throw new UnauthorizedException("Selected user does not belong to this Bachat Gat");
        }

        if (!user.isActive()) {
            throw new UnauthorizedException("User account is inactive. Please contact your group administrator.");
        }

        if (user.getGroupId() != null && groupRepository.findById(user.getGroupId()).isEmpty()) {
            throw new UnauthorizedException("This Bachat Gat is inactive.");
        }
        if (user.getMemberId() != null && dataService.findMemberByMemberId(user.getMemberId()).isEmpty()) {
            throw new UnauthorizedException("This member account is inactive.");
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPassword())) {
            throw new UnauthorizedException("Invalid password. Please check your credentials.");
        }

        String token = tokenProvider.generateToken(user);

        String groupCode = "";
        String groupName = "";
        String groupNameMr = "";
        String groupNameHi = "";
        if (user.getGroupId() != null) {
            Optional<Group> groupOpt = groupRepository.findById(user.getGroupId());
            if (groupOpt.isPresent()) {
                Group g = groupOpt.get();
                groupCode = g.getGroupCode() != null ? g.getGroupCode() : g.getId();
                groupName = g.getGroupName();
                groupNameMr = g.getGroupNameMr() != null ? g.getGroupNameMr() : g.getGroupName();
                groupNameHi = g.getGroupNameHi() != null ? g.getGroupNameHi() : g.getGroupName();
            }
        }

        LoginResponse response = new LoginResponse(
                token,
                user.getId(),
                user.getUsername(),
                user.getFullName(),
                user.getRole(),
                user.getGroupId(),
                groupName,
                user.getMemberId(),
                user.getPreferredLanguage()
        );
        response.setFullNameMr(user.getFullNameMr() != null ? user.getFullNameMr() : user.getFullName());
        response.setFullNameHi(user.getFullNameHi() != null ? user.getFullNameHi() : user.getFullName());
        response.setGroupCode(groupCode);
        response.setGroupNameMr(groupNameMr);
        response.setGroupNameHi(groupNameHi);
        response.setFirstLogin(user.isFirstLogin());
        String desig = user.getDesignation();
        if (desig == null || desig.isBlank()) {
            if (user.getRole() == Role.ADMIN || user.getRole() == Role.PRESIDENT) {
                desig = "PRESIDENT";
            } else if (user.getRole() == Role.SECRETARY) {
                desig = "SECRETARY";
            } else if (user.getRole() == Role.TREASURER) {
                desig = "TREASURER";
            } else if (user.getRole() == Role.MEMBER || user.getRole() == Role.USER) {
                desig = "MEMBER";
            }
        }
        response.setDesignation(desig);
        if ("PRESIDENT".equalsIgnoreCase(desig) && response.getRole() == Role.ADMIN) {
            response.setRole(Role.PRESIDENT);
        }
        if ("MEMBER".equalsIgnoreCase(desig) && response.getRole() == Role.USER) {
            response.setRole(Role.MEMBER);
        }

        return response;
    }
```


## JSON login request

[LoginRequest.java](../src/main/java/com/bachatgat/dto/LoginRequest.java)

```java
package com.bachatgat.dto;

import jakarta.validation.constraints.NotBlank;

public class LoginRequest {
    private String username;

    @NotBlank(message = "Password is required")
    private String password;

    private String groupId;
    private String memberId;

    public LoginRequest() {}

    public LoginRequest(String username, String password) {
        this.username = username;
        this.password = password;
    }

    public LoginRequest(String groupId, String memberId, String password) {
        this.groupId = groupId;
        this.memberId = memberId;
        this.password = password;
    }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPassword() { return password; }
    public void setPassword(String password) { this.password = password; }
    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }
    public String getMemberId() { return memberId; }
    public void setMemberId(String memberId) { this.memberId = memberId; }
}
```


## JSON login result

[LoginResponse.java](../src/main/java/com/bachatgat/dto/LoginResponse.java)

```java
package com.bachatgat.dto;

import com.bachatgat.model.Role;

public class LoginResponse {
    private String token;
    private String type = "Bearer";
    private String userId;
    private String username;
    private String fullName;
    private String fullNameMr;
    private String fullNameHi;
    private Role role;
    private String groupId;
    private String groupCode;
    private String groupName;
    private String groupNameMr;
    private String groupNameHi;
    private String memberId;
    private String preferredLanguage;
    private String designation;
    private boolean firstLogin = false;

    public LoginResponse() {}

    public LoginResponse(String token, String userId, String username, String fullName, Role role, String groupId, String groupName, String memberId, String preferredLanguage) {
        this.token = token;
        this.userId = userId;
        this.username = username;
        this.fullName = fullName;
        this.role = role;
        this.groupId = groupId;
        this.groupName = groupName;
        this.memberId = memberId;
        this.preferredLanguage = preferredLanguage;
    }

    // Getters and Setters
    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }
    public String getFullNameMr() { return fullNameMr; }
    public void setFullNameMr(String fullNameMr) { this.fullNameMr = fullNameMr; }
    public String getFullNameHi() { return fullNameHi; }
    public void setFullNameHi(String fullNameHi) { this.fullNameHi = fullNameHi; }
    public Role getRole() { return role; }
    public void setRole(Role role) { this.role = role; }
    public String getGroupId() { return groupId; }
    public void setGroupId(String groupId) { this.groupId = groupId; }
    public String getGroupCode() { return groupCode; }
    public void setGroupCode(String groupCode) { this.groupCode = groupCode; }
    public String getGroupName() { return groupName; }
    public void setGroupName(String groupName) { this.groupName = groupName; }
    public String getGroupNameMr() { return groupNameMr; }
    public void setGroupNameMr(String groupNameMr) { this.groupNameMr = groupNameMr; }
    public String getGroupNameHi() { return groupNameHi; }
    public void setGroupNameHi(String groupNameHi) { this.groupNameHi = groupNameHi; }
    public String getMemberId() { return memberId; }
    public void setMemberId(String memberId) { this.memberId = memberId; }
    public String getPreferredLanguage() { return preferredLanguage; }
    public void setPreferredLanguage(String preferredLanguage) { this.preferredLanguage = preferredLanguage; }
    public boolean isFirstLogin() { return firstLogin; }
    public void setFirstLogin(boolean firstLogin) { this.firstLogin = firstLogin; }
    public String getDesignation() { return designation; }
    public void setDesignation(String designation) { this.designation = designation; }
}
```


## Member picker response object

[MemberDropdownDTO.java](../src/main/java/com/bachatgat/dto/MemberDropdownDTO.java)

```java
package com.bachatgat.dto;

public class MemberDropdownDTO {
    private String id;
    private String memberId;
    private String registrationId;
    private String fullName;
    private String fullNameMr;
    private String fullNameHi;
    private String mobileNumber;
    private boolean hasLoginAccount;
    private String role;
    private String designation;
    private String username;

    public MemberDropdownDTO() {}

    public MemberDropdownDTO(String id, String memberId, String registrationId, String fullName,
                             String fullNameMr, String fullNameHi, String mobileNumber, boolean hasLoginAccount) {
        this.id = id;
        this.memberId = memberId;
        this.registrationId = registrationId;
        this.fullName = fullName;
        this.fullNameMr = fullNameMr;
        this.fullNameHi = fullNameHi;
        this.mobileNumber = mobileNumber;
        this.hasLoginAccount = hasLoginAccount;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getMemberId() { return memberId; }
    public void setMemberId(String memberId) { this.memberId = memberId; }
    public String getRegistrationId() { return registrationId; }
    public void setRegistrationId(String registrationId) { this.registrationId = registrationId; }
    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }
    public String getFullNameMr() { return fullNameMr; }
    public void setFullNameMr(String fullNameMr) { this.fullNameMr = fullNameMr; }
    public String getFullNameHi() { return fullNameHi; }
    public void setFullNameHi(String fullNameHi) { this.fullNameHi = fullNameHi; }
    public String getMobileNumber() { return mobileNumber; }
    public void setMobileNumber(String mobileNumber) { this.mobileNumber = mobileNumber; }
    public boolean isHasLoginAccount() { return hasLoginAccount; }
    public void setHasLoginAccount(boolean hasLoginAccount) { this.hasLoginAccount = hasLoginAccount; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getDesignation() { return designation; }
    public void setDesignation(String designation) { this.designation = designation; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
}
```


## Shared JSON response envelope

[ApiResponse.java](../src/main/java/com/bachatgat/dto/ApiResponse.java)

```java
package com.bachatgat.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDateTime;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class ApiResponse<T> {
    private boolean success;
    private String message;
    private T data;
    private LocalDateTime timestamp;

    public ApiResponse() {
        this.timestamp = LocalDateTime.now();
    }

    public ApiResponse(boolean success, String message) {
        this.success = success;
        this.message = message;
        this.timestamp = LocalDateTime.now();
    }

    public ApiResponse(boolean success, String message, T data) {
        this.success = success;
        this.message = message;
        this.data = data;
        this.timestamp = LocalDateTime.now();
    }

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(true, message, data);
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(true, "Operation successful", data);
    }

    public static <T> ApiResponse<T> error(String message) {
        return new ApiResponse<>(false, message, null);
    }

    // Getters and Setters
    public boolean isSuccess() {
        return success;
    }

    public void setSuccess(boolean success) {
        this.success = success;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public T getData() {
        return data;
    }

    public void setData(T data) {
        this.data = data;
    }

    public LocalDateTime getTimestamp() {
        return timestamp;
    }

    public void setTimestamp(LocalDateTime timestamp) {
        this.timestamp = timestamp;
    }
}
```


## User repository adapter

[FirestoreUserRepository.java](../src/main/java/com/bachatgat/repository/FirestoreUserRepository.java)

```java
package com.bachatgat.repository;

import com.bachatgat.model.Role;
import com.bachatgat.model.User;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Transitional Firestore-backed user repository.
 *
 * The legacy store remains the backing implementation during migration. This
 * class gives application services a user-specific contract so the backing
 * implementation can later be moved to direct Firestore queries without
 * changing authentication code.
 */
@Repository
public class FirestoreUserRepository implements UserRepository {
    private final FirestoreDataService legacyStore;

    public FirestoreUserRepository(FirestoreDataService legacyStore) {
        this.legacyStore = legacyStore;
    }

    @Override public Optional<User> findByUsername(String identifier) { return legacyStore.findUserByUsername(identifier); }
    @Override public List<User> findByIdentifier(String identifier) { return legacyStore.findUsersByIdentifier(identifier); }
    @Override public Optional<User> findById(String id) { return legacyStore.findUserById(id); }
    @Override public Optional<User> findByMemberId(String memberId) { return legacyStore.findUserByMemberId(memberId); }
    @Override public List<User> findByRole(Role role) { return legacyStore.findUsersByRole(role); }
    @Override public List<User> findAll() { return legacyStore.getAllUsers(); }
    @Override public User save(User user) { return legacyStore.saveUser(user); }
}
```


## Firestore-backed identifier lookup

[FirestoreDataService.java lines 268–279](../src/main/java/com/bachatgat/repository/FirestoreDataService.java#L268)

```java
    public Optional<User> findUserByUsername(String identifier) {
        ensureLoaded("users");
        if (identifier == null || identifier.isBlank()) return Optional.empty();
        String cleanId = identifier.trim();
        String digitsOnly = cleanId.replaceAll("[^0-9]", "");
        return users.values().stream()
                .filter(u -> (u.getUsername() != null && u.getUsername().equalsIgnoreCase(cleanId))
                        || (u.getEmail() != null && u.getEmail().equalsIgnoreCase(cleanId))
                        || (u.getMobileNumber() != null && (u.getMobileNumber().equalsIgnoreCase(cleanId)
                                || (!digitsOnly.isEmpty() && digitsOnly.length() >= 10 && u.getMobileNumber().replaceAll("[^0-9]", "").endsWith(digitsOnly))))
                        || (u.getMemberId() != null && u.getMemberId().equalsIgnoreCase(cleanId)))
                .findFirst();
```

[FirestoreDataService.java lines 309–320](../src/main/java/com/bachatgat/repository/FirestoreDataService.java#L309)

```java
    public List<User> findUsersByIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) return java.util.Collections.emptyList();
        ensureLoaded("users");
        String cleanId = identifier.trim();
        String digitsOnly = cleanId.replaceAll("[^0-9]", "");
        return users.values().stream()
                .filter(u -> (u.getUsername() != null && u.getUsername().equalsIgnoreCase(cleanId))
                        || (u.getEmail() != null && u.getEmail().equalsIgnoreCase(cleanId))
                        || (u.getMobileNumber() != null && (u.getMobileNumber().equalsIgnoreCase(cleanId)
                                || (!digitsOnly.isEmpty() && digitsOnly.length() >= 10 && u.getMobileNumber().replaceAll("[^0-9]", "").endsWith(digitsOnly))))
                        || (u.getMemberId() != null && u.getMemberId().equalsIgnoreCase(cleanId)))
                .collect(Collectors.toList());
```

[FirestoreDataService.java lines 902–916](../src/main/java/com/bachatgat/repository/FirestoreDataService.java#L902)

```java
    public Optional<Loan> findActiveLoanByMemberId(String memberId) {
        ensureLoaded("loans");
        return uniqueLoans().stream()
                .filter(l -> l.getMemberId().equalsIgnoreCase(memberId) &&
                        (l.getStatus() == LoanStatus.ACTIVE || l.getStatus() == LoanStatus.PARTIALLY_PAID || l.getStatus() == LoanStatus.OVERDUE))
                .findFirst();
    }

    public List<Loan> getLoansByMemberId(String memberId) {
        ensureLoaded("loans");
        return uniqueLoans().stream()
                .filter(l -> l.getMemberId().equalsIgnoreCase(memberId))
                .sorted(Comparator.comparing(Loan::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }
```


## JWT creation and verification

[JwtTokenProvider.java lines 34–70](../src/main/java/com/bachatgat/security/JwtTokenProvider.java#L34)

```java
    public String generateToken(User user) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + expirationMs);

        return Jwts.builder()
                .subject(user.getUsername())
                .issuer(issuer)
                .claim("userId", user.getId())
                .claim("role", user.getRole().name())
                .claim("groupId", user.getGroupId())
                .claim("memberId", user.getMemberId())
                .claim("fullName", user.getFullName())
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(key)
                .compact();
    }

    public String getUsernameFromToken(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        return claims.getSubject();
    }

    public boolean validateToken(String authToken) {
        try {
            Jwts.parser().verifyWith(key).requireIssuer(issuer).build().parseSignedClaims(authToken);
            return true;
        } catch (Exception ex) {
            log.warn("Invalid or expired JWT token: {}", ex.getMessage());
            return false;
        }
    }
}
```


## Authenticate the following request

[JwtAuthenticationFilter.java](../src/main/java/com/bachatgat/security/JwtAuthenticationFilter.java)

```java
package com.bachatgat.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider tokenProvider;
    private final CustomUserDetailsService userDetailsService;

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider, CustomUserDetailsService userDetailsService) {
        this.tokenProvider = tokenProvider;
        this.userDetailsService = userDetailsService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            String jwt = getJwtFromRequest(request);

            if (StringUtils.hasText(jwt) && tokenProvider.validateToken(jwt)) {
                String username = tokenProvider.getUsernameFromToken(jwt);
                UserDetails userDetails = userDetailsService.loadUserByUsername(username);

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (Exception ex) {
            logger.error("Could not set user authentication in security context", ex);
        }

        filterChain.doFilter(request, response);
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
```


## Reload the signed-in user's account

[CustomUserDetailsService.java](../src/main/java/com/bachatgat/security/CustomUserDetailsService.java)

```java
package com.bachatgat.security;

import com.bachatgat.model.User;
import com.bachatgat.repository.UserRepository;
import org.springframework.context.annotation.Lazy;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;

    public CustomUserDetailsService(@Lazy UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new UsernameNotFoundException("User not found with username: " + username));
        return new UserPrincipal(user);
    }
}
```


## Member dashboard entry point and renderer

[dashboard.html lines 554–563](../src/main/resources/static/user/dashboard.html#L554)

```javascript
    document.addEventListener('DOMContentLoaded', async () => {
      // Guard: strictly require logged in user
      if (!Auth.isAuthenticated()) {
        window.location.href = '/login.html';
        return;
      }
      const refresh = () => Promise.all([loadUserDashboard(), loadGroupLoansOverview()]);
      watchDashboardRefresh(() => Auth.getUser()?.groupId, refresh);
      void refresh();
    });
```

[dashboard.html lines 611–782](../src/main/resources/static/user/dashboard.html#L611)

```javascript
    async function loadUserDashboard() {
      const request = ++dashboardRequest;
      const content = document.getElementById('dashboard-data');
      const freshness = document.getElementById('dashboard-freshness');
      try {
        await api.getUserDashboard((data, snapshot) => {
          if (request !== dashboardRequest) return;
          renderUserDashboard(data);
          content.hidden = false;
          freshness.textContent = dashboardFreshness(snapshot);
        });
      } catch (err) {
        if (request !== dashboardRequest) return;
        content.hidden = true;
        window.currentPaymentContext = null;
        freshness.textContent = 'Dashboard unavailable. ' + err.message;
      }
    }

    function renderUserDashboard(d) {
        document.getElementById('welcome-title').textContent = `Welcome, ${d.memberName || 'Member'}`;
        document.getElementById('hero-member-id').textContent = d.memberId;
        document.getElementById('hero-reg-id').textContent = d.registrationId || 'BG-MH-2026-0001';
        document.getElementById('top-group-name').textContent = d.groupName || 'Mahila Pragati Bachat Gat';
        document.getElementById('current-user-name').textContent = d.memberName || 'Member';

        // Savings & Shares
        document.getElementById('u-total-savings').textContent = Common.formatIndianCurrency(d.myTotalSavings);
        document.getElementById('u-bachat-savings').textContent = Common.formatIndianCurrency(d.myBachatSavings);
        if (document.getElementById('u-my-income')) {
          document.getElementById('u-my-income').textContent = Common.formatIndianCurrency(d.myIncome || 0);
        }
        if (document.getElementById('u-my-penalties')) {
          document.getElementById('u-my-penalties').textContent = Common.formatIndianCurrency(d.myPenalties || 0);
        }
        if (document.getElementById('u-net-position')) {
          document.getElementById('u-net-position').textContent = Common.formatIndianCurrency(d.netFinancialPosition || 0);
        }

        // Loans
        document.getElementById('u-loan-outstanding').textContent = Common.formatIndianCurrency(d.myLoanOutstanding);
        document.getElementById('u-loan-sanctioned').textContent = Common.formatIndianCurrency(d.myLoanAmount);
        document.getElementById('u-loan-rate').textContent = Common.formatMonthlyRate(d.myInterestRate);

        // Next Payment
        document.getElementById('u-next-payment').textContent = Common.formatIndianCurrency(d.nextPaymentAmount);
        document.getElementById('u-next-due-date').textContent = d.nextPaymentDueDate ? Common.formatDate(d.nextPaymentDueDate) : 'No Dues';

        // Group Transparency Metrics
        if (document.getElementById('u-group-remaining-funds')) {
          document.getElementById('u-group-remaining-funds').textContent = Common.formatIndianCurrency(d.groupRemainingFunds || 0);
        }
        if (document.getElementById('u-group-loans-disbursed')) {
          document.getElementById('u-group-loans-disbursed').textContent = Common.formatIndianCurrency(d.groupLoansDisbursed || 0);
        }

        // Active Loan Card
        if (d.activeLoan) {
          document.getElementById('u-card-loan-id').textContent = d.activeLoan.id;
          document.getElementById('u-card-principal').textContent = Common.formatIndianCurrency(d.activeLoan.principalAmount);
          document.getElementById('u-card-rate').textContent = Common.formatMonthlyLoanRate(d.activeLoan);
          document.getElementById('u-card-interest-paid').textContent = Common.formatIndianCurrency(d.activeLoan.interestPaid);
          document.getElementById('u-card-net-due').textContent = Common.formatIndianCurrency(parseFloat(d.activeLoan.outstandingPrincipal || 0) + parseFloat(d.activeLoan.outstandingInterest || 0));
          document.getElementById('u-loan-status-badge').innerHTML = Common.getLoanStatusBadge(d.activeLoan.status);
        } else {
          document.getElementById('loan-card-content').innerHTML = `
            <div style="text-align: center; padding: 1.5rem 0;" class="text-muted">
              <i class="bi bi-shield-check" style="font-size: 2rem; color: var(--success);"></i>
              <p class="mt-2 mb-3">No active loans outstanding.</p>
              <a href="/user/loan-application.html" class="btn-primary-custom" style="padding: 0.4rem 0.8rem; font-size: 0.85rem;">
                Apply for New Loan
              </a>
            </div>
          `;
          document.getElementById('u-loan-status-badge').textContent = '';
        }

        // Upcoming Month Payment Card (Requirements 36, 37, 38)
        const now = new Date();
        const monthNames = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
        const currentMonthName = monthNames[now.getMonth()];
        const currentYear = now.getFullYear();

        document.getElementById('u-upcoming-month-year').textContent = `${currentMonthName} ${currentYear}`;

        // The group's configured Monthly Bachat is the only source of truth.
        // Never use a page-level fallback amount here.
        const shareAmt = parseFloat(d.pendingCollection || 0);
        document.getElementById('u-upcoming-share').textContent = Common.formatIndianCurrency(shareAmt);

        let emiAmt = 0;
        let princAmt = 0;
        let intAmt = 0;
        if (d.loanPaymentAvailable && d.activeLoan && parseFloat(d.activeLoan.totalOutstanding || 0) > 0) {
          emiAmt = parseFloat(d.currentEmi ?? d.nextPaymentAmount ?? 0);
          intAmt = parseFloat(d.currentInterest ?? 0);
          princAmt = parseFloat(d.currentPrincipal ?? Math.max(0, emiAmt - intAmt));

          document.getElementById('u-upcoming-emi').textContent = Common.formatIndianCurrency(emiAmt);
          document.getElementById('u-upcoming-principal').textContent = Common.formatIndianCurrency(princAmt);
          document.getElementById('u-upcoming-interest').textContent = Common.formatIndianCurrency(intAmt);
          document.getElementById('u-emi-breakdown-row').style.display = 'table-row';
        } else {
          document.getElementById('u-upcoming-emi').textContent = '₹0';
          document.getElementById('u-emi-breakdown-row').style.display = 'none';
        }

        const lateFee = parseFloat(d.myPenalties || 0);
        document.getElementById('u-upcoming-late-fee').textContent = Common.formatIndianCurrency(lateFee);

        const totalDue = shareAmt + emiAmt + lateFee;
        document.getElementById('u-upcoming-total').textContent = Common.formatIndianCurrency(totalDue);

        // Store payment context
        window.currentPaymentContext = {
          totalDue: totalDue,
          shareAmt: shareAmt,
          emiAmt: emiAmt,
          princAmt: princAmt,
          intAmt: intAmt,
          extraLoanAmt: 0,
          lateFee: lateFee,
          activeLoanId: d.loanPaymentAvailable && d.activeLoan ? d.activeLoan.id : null,
          groupName: d.groupName || 'Mahila Pragati Bachat Gat',
          regId: d.registrationId || 'BG-MH-2026-0001',
          memberName: d.memberName || 'Member',
          memberId: d.memberId
        };

        const nextDueDateStr = (d.nextBachatDueDate || d.nextPaymentDueDate) ? Common.formatDate(d.nextBachatDueDate || d.nextPaymentDueDate) : '—';
        document.getElementById('u-upcoming-due-date').textContent = nextDueDateStr;

        const isCleared = totalDue <= 0;
        const statusBadge = document.getElementById('u-upcoming-status-badge');
        if (isCleared) {
          statusBadge.textContent = d.bachatStarted ? 'PAID' : 'NOT STARTED';
          statusBadge.className = 'status-badge badge-active';
          document.getElementById('btn-pay-now').disabled = true;
          document.getElementById('btn-pay-now').textContent = d.bachatStarted ? 'Paid for this Month' : 'Monthly Bachat not started';
          document.getElementById('btn-pay-now').style.opacity = '0.6';
        } else {
          statusBadge.textContent = 'UPCOMING';
          statusBadge.className = 'status-badge badge-warning';
          document.getElementById('btn-pay-now').disabled = false;
          document.getElementById('btn-pay-now').innerHTML = '<i class="bi bi-credit-card-2-front-fill"></i> Pay Now';
          document.getElementById('btn-pay-now').style.opacity = '1';
        }

        // Transactions
        renderRecentTransactions(d.recentTransactions || []);

    }

    async function loadPaymentDetails() {
      const button = document.getElementById('btn-pay-now');
      button.disabled = true;
      try {
        const data = await api.getUserDashboard();
        ++dashboardRequest;
        renderUserDashboard(data);
        document.getElementById('dashboard-freshness').textContent =
          dashboardFreshness({state: 'network', savedAt: Date.now()});
        if (!button.disabled) openPaymentModal();
      } catch (err) {
        if (err.status === 401 || err.status === 403) {
          document.getElementById('dashboard-data').hidden = true;
          window.currentPaymentContext = null;
        }
        button.disabled = false;
        Common.showToast('Could not verify the amount due: ' + err.message, 'danger');
      }
    }
```

[dashboard.html lines 974–997](../src/main/resources/static/user/dashboard.html#L974)

```javascript
    function renderRecentTransactions(txns) {
      const tbody = document.getElementById('user-recent-txns-tbody');
      if (!txns || txns.length === 0) {
        tbody.innerHTML = `<tr><td colspan="4" class="text-center py-3 text-muted">No transactions recorded yet.</td></tr>`;
        return;
      }

      tbody.innerHTML = txns.map(t => {
        const isInflow = ['MEMBER_SAVING', 'SHARE_CONTRIBUTION', 'LOAN_REPAYMENT', 'EXTRA_LOAN_PAYMENT'].includes(t.type);
        return `
          <tr>
            <td>${Common.formatDate(t.date || t.createdAt)}</td>
            <td><span class="badge" style="background: var(--bg-main); color: var(--text-main);">${escapeHtml(t.type.replace('_', ' '))}</span></td>
            <td style="text-align: right;"><strong class="${isInflow ? 'text-success' : 'text-danger'}">${Common.formatIndianCurrency(t.amount)}</strong></td>
            <td><small class="text-muted">${escapeHtml(t.description || '-')}</small></td>
          </tr>
        `;
      }).join('');
    }

    function escapeHtml(str) {
      if (!str) return '';
      return String(str).replace(/[&<>"']/g, m => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[m]));
    }
```


## Savings page request and renderer

[savings.html lines 192–277](../src/main/resources/static/user/savings.html#L192)

```javascript
    document.addEventListener('DOMContentLoaded', async () => {
      if (!Auth.isAuthenticated()) {
        window.location.href = '/login.html';
        return;
      }
      try {
        const [collections, statement] = await Promise.all([
          api.getMySavings(),
          api.getMyStatement()
        ]);
        renderSavings(collections, statement);
      } catch (err) {
        Common.showToast('Failed to load savings history: ' + err.message, 'danger');
      }
    });

    function renderSavings(records, statement) {
      let totalPaid = 0;
      let totalPending = 0;

      records.forEach(r => {
        totalPaid += parseFloat(r.paidAmount || 0);
        totalPending += parseFloat(r.pendingAmount || 0);
      });

      const member = (statement && statement.member) ? statement.member : {};
      const totalSavingsBalance = Number(statement?.overallSavingsBalance ?? member.totalSavingsBalance ?? totalPaid);
      const totalLoanInterestReceived = parseFloat(member.totalLoanInterestReceived || 0);
      const totalOtherIncomeDistributed = parseFloat(member.totalOtherIncomeDistributed || 0);
      const totalDividends = totalLoanInterestReceived + totalOtherIncomeDistributed;

      document.getElementById('u-sav-total').textContent = Common.formatIndianCurrency(totalSavingsBalance);
      document.getElementById('u-sav-paid').textContent = Common.formatIndianCurrency(totalPaid);
      document.getElementById('u-sav-pending').textContent = Common.formatIndianCurrency(totalPending);
      if (document.getElementById('u-sav-dividends')) {
        document.getElementById('u-sav-dividends').textContent = Common.formatIndianCurrency(totalDividends);
      }
      if (document.getElementById('user-monthly-share-badge') && member.monthlyBachatAmount) {
        document.getElementById('user-monthly-share-badge').innerHTML = `Monthly Bachat: <strong>${Common.formatIndianCurrency(member.monthlyBachatAmount)}</strong>`;
      }

      // 1. Render Monthly Collections
      const tbody = document.getElementById('user-savings-tbody');
      if (!records || records.length === 0) {
        tbody.innerHTML = `<tr><td colspan="7" class="text-center py-4 text-muted">No monthly records found.</td></tr>`;
      } else {
        tbody.innerHTML = records.map(r => `
          <tr>
            <td><strong style="color: var(--primary);">${String(r.month).padStart(2, '0')}/${r.year}</strong></td>
            <td style="text-align: right;">${Common.formatIndianCurrency(r.expectedAmount)}</td>
            <td style="text-align: right; color: var(--success); font-weight: 600;">${Common.formatIndianCurrency(r.paidAmount)}</td>
            <td style="text-align: right; color: ${parseFloat(r.pendingAmount) > 0 ? 'var(--danger)' : 'var(--text-muted)'}; font-weight: 600;">${Common.formatIndianCurrency(r.pendingAmount)}</td>
            <td>${Common.formatDate(r.paymentDate)}</td>
            <td><span class="status-badge badge-${r.status.toLowerCase()}">${escapeHtml(r.status)}</span></td>
            <td><small class="text-muted">${escapeHtml(r.recordedBy || 'SYSTEM')}</small></td>
          </tr>
        `).join('');
      }

      // 2. Render Dividends & Income Distributions
      const divTbody = document.getElementById('user-dividends-tbody');
      const allTxns = (statement && statement.transactions) ? statement.transactions : [];
      const divTxns = allTxns.filter(t => t.type === 'MEMBER_INCOME_DISTRIBUTION' || t.category === 'DISTRIBUTION');

      if (!divTxns || divTxns.length === 0) {
        divTbody.innerHTML = `<tr><td colspan="5" class="text-center py-4 text-muted">No income distributions credited yet. When group loan interest or income is distributed, it will appear here and increase your savings balance.</td></tr>`;
      } else {
        divTbody.innerHTML = divTxns.map(t => {
          const amt = parseFloat(t.amount || 0);
          return `
            <tr>
              <td><strong>${Common.formatDate(t.date || t.createdAt)}</strong></td>
              <td><span class="badge" style="background: rgba(14, 165, 233, 0.15); color: #0284c7; font-weight: 600;">INCOME DIVIDEND</span></td>
              <td>${escapeHtml(t.description || 'Income Distribution')}</td>
              <td style="text-align: right; font-weight: 700; color: var(--success);">+${Common.formatIndianCurrency(amt)}</td>
              <td><span class="badge" style="background: #ecfdf5; color: #065f46; font-weight: 600;"><i class="bi bi-check-circle-fill"></i> Added to Savings</span></td>
            </tr>
          `;
        }).join('');
      }
    }

    function escapeHtml(str) {
      if (!str) return '';
      return String(str).replace(/[&<>"']/g, m => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[m]));
    }
```


## Member-only controller handlers

[CurrentUserController.java lines 25–27](../src/main/java/com/bachatgat/controller/CurrentUserController.java#L25)

```java
@RestController
@RequestMapping("/api/me")
public class CurrentUserController {
```

[CurrentUserController.java lines 62–68](../src/main/java/com/bachatgat/controller/CurrentUserController.java#L62)

```java
    private String requireMemberId(UserPrincipal principal) {
        if (principal == null || principal.getMemberId() == null || principal.getMemberId().isEmpty()) {
            throw new ForbiddenException("Logged-in user is not associated with an active member profile.");
        }
        return principal.getMemberId();
    }

```

[CurrentUserController.java lines 76–88](../src/main/java/com/bachatgat/controller/CurrentUserController.java#L76)

```java
    @GetMapping("/dashboard")
    public ResponseEntity<ApiResponse<DashboardUserDTO>> getDashboard(@AuthenticationPrincipal UserPrincipal principal) {
        String memberId = requireMemberId(principal);
        DashboardUserDTO dashboard = dashboardService.getUserDashboard(memberId);
        return ResponseEntity.ok(ApiResponse.ok(dashboard));
    }

    @GetMapping("/savings")
    public ResponseEntity<ApiResponse<List<CollectionRecord>>> getMySavings(@AuthenticationPrincipal UserPrincipal principal) {
        String memberId = requireMemberId(principal);
        List<CollectionRecord> collections = collectionService.getMemberCollections(memberId);
        return ResponseEntity.ok(ApiResponse.ok(collections));
    }
```

[CurrentUserController.java lines 280–285](../src/main/java/com/bachatgat/controller/CurrentUserController.java#L280)

```java
    @GetMapping("/statement")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getMyStatement(@AuthenticationPrincipal UserPrincipal principal) {
        String memberId = requireMemberId(principal);
        Map<String, Object> statement = reportService.getMemberStatement(memberId);
        return ResponseEntity.ok(ApiResponse.ok(statement));
    }
```


## Dashboard calculations and response construction

[DashboardService.java lines 159–269](../src/main/java/com/bachatgat/service/DashboardService.java#L159)

```java
    private static BigDecimal monthlyLoanRate(Loan loan) {
        if (loan.getInterestRate() == null) return null;
        return "MONTHLY".equalsIgnoreCase(loan.getInterestRateBasis()) ? loan.getInterestRate()
                : com.bachatgat.util.FinancialCalculator.monthlyRate(null, loan.getInterestRate());
    }

    public DashboardUserDTO getUserDashboard(String memberId) {
        Member member = dataService.findMemberByMemberId(memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Member profile not found for: " + memberId));

        DashboardUserDTO dto = new DashboardUserDTO();
        dto.setMemberName(member.getFullName());
        dto.setMemberId(member.getMemberId());
        dto.setGroupName(member.getGroupName());
        dto.setMembershipStatus(member.getStatus().name());

        Group group = dataService.findGroupById(member.getGroupId()).orElse(null);
        LocalDate today = MonthlyBachatCalendar.today();
        List<CollectionRecord> history = null;
        if (group != null) {
            dto.setRegistrationId(group.getRegistrationId());

            var currentMonth = java.time.YearMonth.from(today);
            boolean bachatStarted = MonthlyBachatCalendar.eligible(group, member, currentMonth);
            dto.setBachatStarted(bachatStarted);
            history = collectionService.getMemberHistory(member.getMemberId());
            dto.setNextBachatDueDate(collectionService.getNextBachatDueDate(group, member, history, today));
            GroupMasterData currentRules = dataService.getMasterDataForDate(group.getId(), today).orElse(null);
            BigDecimal monthlyBachat = currentRules != null && currentRules.getMonthlyBachatAmount() != null
                    ? currentRules.getMonthlyBachatAmount()
                    : (group.getMonthlyBachatAmount() != null ? group.getMonthlyBachatAmount() : BigDecimal.ZERO);
            dto.setMonthlyBachatAmount(monthlyBachat);
            dto.setPendingCollection(bachatStarted ? monthlyBachat : BigDecimal.ZERO);

            String currentBusinessKey = group.getId() + "_" + member.getMemberId() + "_"
                    + today.getMonthValue() + "_" + today.getYear();
            history.stream().filter(record -> bachatStarted && currentBusinessKey.equals(record.getBusinessKey()))
                    .findFirst().ifPresent(currentCollection -> {
                if (currentCollection.getExpectedAmount() != null) {
                    dto.setMonthlyBachatAmount(currentCollection.getExpectedAmount());
                }
                BigDecimal expected = currentCollection.getExpectedAmount() != null
                        ? currentCollection.getExpectedAmount() : BigDecimal.ZERO;
                BigDecimal paid = currentCollection.getPaidAmount() != null
                        ? currentCollection.getPaidAmount() : BigDecimal.ZERO;
                dto.setPendingCollection(expected.subtract(paid).max(BigDecimal.ZERO));
            });

            GroupFundService.FundBreakdown fund = groupFundService.getFundBreakdown(group.getId());
            BigDecimal availableCash = fund.availableFund();

            dto.setGroupRemainingFunds(availableCash);
            dto.setGroupLoansDisbursed(fund.loansDisbursed());
        }

        dto.setMyTotalSavings(member.overallSavingsBalance());
        dto.setMyBachatSavings(member.getStatus() == MemberStatus.EXITED ? dto.getMyTotalSavings()
                : dto.getMyTotalSavings().subtract(member.getMyIncome()));
        dto.setMyCurrentShare(member.getCurrentShareBalance() != null ? member.getCurrentShareBalance() : BigDecimal.ZERO);
        dto.setMyIncome(member.getMyIncome());
        dto.setMyPenalties(collectionService.getCurrentPenalty(member, today, history));
        dto.setNetFinancialPosition(member.getTotalFinancialPosition());

        // Fetch active loan
        dataService.findActiveLoanByMemberId(member.getMemberId()).filter(loan -> member.getGroupId().equals(loan.getGroupId())).ifPresent(loan -> {
            boolean available = LoanScheduleCalculatorSupport.acceptsPaymentsOn(loan, today);
            dto.setLoanPaymentAvailable(available);
            dto.setActiveLoanId(loan.getLoanId());
            dto.setMyLoanAmount(loan.getPrincipalAmount());
            dto.setMyLoanOutstanding(loan.getOutstandingPrincipal() != null ? loan.getOutstandingPrincipal() : loan.getTotalOutstanding());
            dto.setMyInterestRate(monthlyLoanRate(loan));
            dto.setTotalInterestPaid(loan.getInterestPaid());
            dto.setNextPaymentAmount(loan.getMonthlyInstallment());
            dto.setNextPaymentDueDate(loan.getNextDueDate());
            List<LoanRepaymentSchedule> remainingSchedule = dataService.getLoanSchedule(loan.getId()).stream()
                    .filter(item -> item.getStatus() != RepaymentStatus.PAID)
                    .toList();
            if (!remainingSchedule.isEmpty()) {
                LoanRepaymentSchedule current = remainingSchedule.get(0);
                BigDecimal paid = nz(current.getPaidAmount());
                BigDecimal scheduledInterest = nz(current.getInterestAmount());
                BigDecimal interestDue = scheduledInterest.subtract(paid.min(scheduledInterest)).max(BigDecimal.ZERO);
                BigDecimal principalAlreadyPaid = paid.subtract(scheduledInterest).max(BigDecimal.ZERO);
                BigDecimal principalDue = nz(current.getPrincipalAmount()).subtract(principalAlreadyPaid).max(BigDecimal.ZERO);
                BigDecimal currentDue = interestDue.add(principalDue);
                dto.setCurrentEmi(available ? currentDue : BigDecimal.ZERO);
                dto.setCurrentPrincipal(available ? principalDue : BigDecimal.ZERO);
                dto.setCurrentInterest(available ? interestDue : BigDecimal.ZERO);
                dto.setNextPaymentAmount(currentDue);
                dto.setNextPaymentDueDate(current.getDueDate());
                dto.setRemainingTenure(remainingSchedule.size());
            }
            if (remainingSchedule.size() > 1) {
                LoanRepaymentSchedule next = remainingSchedule.get(1);
                dto.setNextEmi(nz(next.getTotalDue()));
                dto.setNextPrincipal(nz(next.getPrincipalAmount()));
                dto.setNextInterest(nz(next.getInterestAmount()));
            }
            dto.setActiveLoan(loan);
        });

        // Member's own transactions strictly
        List<Transaction> memberTxns = dataService.getTransactionsByMemberId(member.getMemberId());
        dto.setRecentTransactions(memberTxns.stream().limit(10).toList());

        return dto;
    }

    private BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
```


## Dashboard JSON contract

[DashboardUserDTO.java](../src/main/java/com/bachatgat/dto/DashboardUserDTO.java)

```java
package com.bachatgat.dto;

import com.bachatgat.model.Loan;
import com.bachatgat.model.Transaction;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public class DashboardUserDTO {
    private String memberName;
    private String memberId;
    private String groupName;
    private String registrationId;
    private String membershipStatus;

    // Self savings & shares
    private BigDecimal myTotalSavings = BigDecimal.ZERO;
    private BigDecimal myBachatSavings = BigDecimal.ZERO;
    private BigDecimal myCurrentShare = BigDecimal.ZERO;
    private BigDecimal myIncome = BigDecimal.ZERO;           // Allocated loan interest + other group income
    private BigDecimal myPenalties = BigDecimal.ZERO;        // Pending penalties/late fees
    private BigDecimal netFinancialPosition = BigDecimal.ZERO; // Savings + Income - Loan - Penalties
    private BigDecimal pendingCollection = BigDecimal.ZERO;
    private BigDecimal monthlyBachatAmount = BigDecimal.ZERO;

    // Self loan details
    private String activeLoanId;
    private boolean loanPaymentAvailable;
    private BigDecimal myLoanAmount = BigDecimal.ZERO;
    private BigDecimal myLoanOutstanding = BigDecimal.ZERO;
    private BigDecimal myInterestRate = BigDecimal.ZERO;
    private BigDecimal totalInterestPaid = BigDecimal.ZERO;
    private BigDecimal nextPaymentAmount = BigDecimal.ZERO;
    private LocalDate nextPaymentDueDate;
    private LocalDate nextBachatDueDate;
    private boolean bachatStarted;
    private BigDecimal currentEmi = BigDecimal.ZERO;
    private BigDecimal currentPrincipal = BigDecimal.ZERO;
    private BigDecimal currentInterest = BigDecimal.ZERO;
    private BigDecimal nextEmi = BigDecimal.ZERO;
    private BigDecimal nextPrincipal = BigDecimal.ZERO;
    private BigDecimal nextInterest = BigDecimal.ZERO;
    private int remainingTenure;

    private Loan activeLoan;
    private List<Transaction> recentTransactions = new ArrayList<>();

    // Group financial transparency
    private BigDecimal groupRemainingFunds = BigDecimal.ZERO;
    private BigDecimal groupLoansDisbursed = BigDecimal.ZERO;

    public DashboardUserDTO() {}

    // Getters and Setters
    public String getMemberName() { return memberName; }
    public void setMemberName(String memberName) { this.memberName = memberName; }
    public String getMemberId() { return memberId; }
    public void setMemberId(String memberId) { this.memberId = memberId; }
    public String getGroupName() { return groupName; }
    public void setGroupName(String groupName) { this.groupName = groupName; }
    public String getRegistrationId() { return registrationId; }
    public void setRegistrationId(String registrationId) { this.registrationId = registrationId; }
    public String getMembershipStatus() { return membershipStatus; }
    public void setMembershipStatus(String membershipStatus) { this.membershipStatus = membershipStatus; }
    public BigDecimal getMyTotalSavings() { return myTotalSavings; }
    public void setMyTotalSavings(BigDecimal myTotalSavings) { this.myTotalSavings = myTotalSavings; }
    public BigDecimal getMyBachatSavings() { return myBachatSavings; }
    public void setMyBachatSavings(BigDecimal myBachatSavings) { this.myBachatSavings = myBachatSavings; }
    public BigDecimal getMyCurrentShare() { return myCurrentShare; }
    public void setMyCurrentShare(BigDecimal myCurrentShare) { this.myCurrentShare = myCurrentShare; }
    public BigDecimal getMyIncome() { return myIncome; }
    public void setMyIncome(BigDecimal myIncome) { this.myIncome = myIncome; }
    public BigDecimal getMyPenalties() { return myPenalties; }
    public void setMyPenalties(BigDecimal myPenalties) { this.myPenalties = myPenalties; }
    public BigDecimal getNetFinancialPosition() { return netFinancialPosition; }
    public void setNetFinancialPosition(BigDecimal netFinancialPosition) { this.netFinancialPosition = netFinancialPosition; }
    public BigDecimal getPendingCollection() { return pendingCollection; }
    public void setPendingCollection(BigDecimal pendingCollection) { this.pendingCollection = pendingCollection; }
    public BigDecimal getMonthlyBachatAmount() { return monthlyBachatAmount; }
    public void setMonthlyBachatAmount(BigDecimal monthlyBachatAmount) { this.monthlyBachatAmount = monthlyBachatAmount; }
    public boolean isLoanPaymentAvailable() { return loanPaymentAvailable; }
    public void setLoanPaymentAvailable(boolean value) { loanPaymentAvailable = value; }

    public String getActiveLoanId() { return activeLoanId; }
    public void setActiveLoanId(String activeLoanId) { this.activeLoanId = activeLoanId; }
    public BigDecimal getMyLoanAmount() { return myLoanAmount; }
    public void setMyLoanAmount(BigDecimal myLoanAmount) { this.myLoanAmount = myLoanAmount; }
    public BigDecimal getMyLoanOutstanding() { return myLoanOutstanding; }
    public void setMyLoanOutstanding(BigDecimal myLoanOutstanding) { this.myLoanOutstanding = myLoanOutstanding; }
    public BigDecimal getMyInterestRate() { return myInterestRate; }
    public void setMyInterestRate(BigDecimal myInterestRate) { this.myInterestRate = myInterestRate; }
    public BigDecimal getTotalInterestPaid() { return totalInterestPaid; }
    public void setTotalInterestPaid(BigDecimal totalInterestPaid) { this.totalInterestPaid = totalInterestPaid; }
    public BigDecimal getNextPaymentAmount() { return nextPaymentAmount; }
    public void setNextPaymentAmount(BigDecimal nextPaymentAmount) { this.nextPaymentAmount = nextPaymentAmount; }
    public LocalDate getNextPaymentDueDate() { return nextPaymentDueDate; }
    public LocalDate getNextBachatDueDate() { return nextBachatDueDate; }
    public void setNextBachatDueDate(LocalDate nextBachatDueDate) { this.nextBachatDueDate = nextBachatDueDate; }
    public boolean isBachatStarted() { return bachatStarted; }
    public void setBachatStarted(boolean bachatStarted) { this.bachatStarted = bachatStarted; }
    public void setNextPaymentDueDate(LocalDate nextPaymentDueDate) { this.nextPaymentDueDate = nextPaymentDueDate; }
    public BigDecimal getCurrentEmi() { return currentEmi; }
    public void setCurrentEmi(BigDecimal currentEmi) { this.currentEmi = currentEmi; }
    public BigDecimal getCurrentPrincipal() { return currentPrincipal; }
    public void setCurrentPrincipal(BigDecimal currentPrincipal) { this.currentPrincipal = currentPrincipal; }
    public BigDecimal getCurrentInterest() { return currentInterest; }
    public void setCurrentInterest(BigDecimal currentInterest) { this.currentInterest = currentInterest; }
    public BigDecimal getNextEmi() { return nextEmi; }
    public void setNextEmi(BigDecimal nextEmi) { this.nextEmi = nextEmi; }
    public BigDecimal getNextPrincipal() { return nextPrincipal; }
    public void setNextPrincipal(BigDecimal nextPrincipal) { this.nextPrincipal = nextPrincipal; }
    public BigDecimal getNextInterest() { return nextInterest; }
    public void setNextInterest(BigDecimal nextInterest) { this.nextInterest = nextInterest; }
    public int getRemainingTenure() { return remainingTenure; }
    public void setRemainingTenure(int remainingTenure) { this.remainingTenure = remainingTenure; }
    public Loan getActiveLoan() { return activeLoan; }
    public void setActiveLoan(Loan activeLoan) { this.activeLoan = activeLoan; }
    public List<Transaction> getRecentTransactions() { return recentTransactions; }
    public void setRecentTransactions(List<Transaction> recentTransactions) { this.recentTransactions = recentTransactions; }

    public BigDecimal getGroupRemainingFunds() { return groupRemainingFunds != null ? groupRemainingFunds : BigDecimal.ZERO; }
    public void setGroupRemainingFunds(BigDecimal groupRemainingFunds) { this.groupRemainingFunds = groupRemainingFunds; }
    public BigDecimal getGroupLoansDisbursed() { return groupLoansDisbursed != null ? groupLoansDisbursed : BigDecimal.ZERO; }
    public void setGroupLoansDisbursed(BigDecimal groupLoansDisbursed) { this.groupLoansDisbursed = groupLoansDisbursed; }
}
```


## Savings and net-position calculations

[Member.java lines 98–129](../src/main/java/com/bachatgat/model/Member.java#L98)

```java
    public BigDecimal getMyIncome() {
        BigDecimal loanInt = totalLoanInterestReceived != null ? totalLoanInterestReceived : BigDecimal.ZERO;
        BigDecimal otherInc = totalOtherIncomeDistributed != null ? totalOtherIncomeDistributed : BigDecimal.ZERO;
        return loanInt.add(otherInc);
    }

    public BigDecimal overallSavingsBalance() {
        BigDecimal savings = totalSavingsBalance != null ? totalSavingsBalance : BigDecimal.ZERO;
        if (status == MemberStatus.EXITED) return savings;
        // The share ledger includes both kinds of income. Older releases also
        // included other income in stored savings, so adding it again would
        // give those members a duplicate credit.
        return currentShareBalance != null ? currentShareBalance : savings.add(getTotalOtherIncomeDistributed());
    }

    public BigDecimal bachatCapitalBeforeExpenses() {
        if (currentShareBalance != null) {
            return currentShareBalance.subtract(getMyIncome()).add(getTotalOtherExpenseDistributed());
        }
        BigDecimal savings = totalSavingsBalance != null ? totalSavingsBalance : BigDecimal.ZERO;
        return savings.subtract(getTotalLoanInterestReceived()).add(getTotalExpenseDeductedFromSavings());
    }

    public BigDecimal getNetMemberBalance() {
        BigDecimal loanOut = currentLoanOutstanding != null ? currentLoanOutstanding : BigDecimal.ZERO;
        BigDecimal penalties = pendingLateFees != null ? pendingLateFees : BigDecimal.ZERO;
        return overallSavingsBalance().subtract(loanOut).subtract(penalties);
    }

    public BigDecimal getTotalFinancialPosition() {
        return getNetMemberBalance();
    }
```


## Statement response construction

[ReportService.java lines 389–413](../src/main/java/com/bachatgat/service/ReportService.java#L389)

```java
    public Map<String, Object> getMemberStatement(String memberId) {
        Map<String, Object> statement = new HashMap<>();
        Member member = dataService.findMemberByMemberId(memberId)
                .or(() -> dataService.findMemberById(memberId))
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with ID: " + memberId));

        Group group = dataService.findGroupById(member.getGroupId()).orElse(null);
        statement.put("group", group);
        statement.put("member", member);
        statement.put("overallSavingsBalance", member.overallSavingsBalance());

        List<CollectionRecord> collections = collectionService.getMemberHistory(member.getMemberId());
        statement.put("collections", collections);

        List<Loan> loans = dataService.getLoansByMemberId(member.getMemberId());
        statement.put("loans", loans);

        List<Transaction> transactions = dataService.getTransactionsByMemberId(member.getMemberId());
        statement.put("transactions", transactions);

        List<MemberAdjustment> adjustments = dataService.getAdjustmentsByMemberId(member.getMemberId());
        statement.put("adjustments", adjustments);

        return statement;
    }
```
