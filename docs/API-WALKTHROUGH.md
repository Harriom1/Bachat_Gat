# Bachat Gat API walkthrough

This guide follows four APIs in the local checkout at commit `bc913bb`. The request and response examples use fictional data. The [source companion](API-WALKTHROUGH-SOURCE.md) contains the complete relevant handlers, service methods, shared request code, and response classes. Run the examples against your local or test instance using a test account.

| Method and URL | Where it is called | Access |
| --- | --- | --- |
| `GET /api/auth/groups/{groupId}/members` | Login, when you select a Bachat Gat | Public |
| `POST /api/auth/login` | Login, when you submit the password form | Public endpoint, credentials checked by the service |
| `GET /api/me/dashboard` | Member dashboard on load and refresh, and when preparing payment details | Signed-in account with a member ID |
| `GET /api/me/statement` | Member Savings on load | Signed-in account with a member ID |

```mermaid
sequenceDiagram
    participant B as Browser
    participant A as api.js
    participant S as Spring backend
    participant F as Firestore-backed repository
    B->>A: Select group
    A->>S: GET group members
    S->>F: Read group, users and members
    S-->>B: JSON populates the person picker
    B->>A: Submit login
    A->>S: POST username, password and selection
    S->>F: Look up account and membership
    S-->>B: JSON with signed token and user details
    B->>A: Open Dashboard or Savings
    A->>S: GET with Authorization Bearer token
    S->>F: Load signed-in user and their records
    S-->>B: JSON rendered as balances and history
```

## How the frontend and backend connect

The HTML pages load `/assets/perf-v2/js/api.js`. Spring's [WebMvcConfig](../src/main/java/com/bachatgat/config/WebMvcConfig.java) serves that URL from the repository's [static/js/api.js](../src/main/resources/static/js/api.js). `API_BASE` is `/api`, so the browser calls APIs on the same origin that served the page.

1. A page calls a method such as `api.login(...)`. The method supplies the URL, HTTP method, and optional JavaScript request object.
2. `request()` turns a normal body into JSON and sets `Content-Type: application/json`. For protected same-origin requests it adds `Authorization: Bearer <token>`. Browser `fetch()` sends the request and waits for the server.
3. A Spring **controller** receives the request. The **service** performs the rules and calculations. The **repository** retrieves the records. Firestore is the underlying storage. Some repository methods read through collections loaded into application memory.
4. The controller gives Spring a `ResponseEntity` containing an HTTP status and a Java object. Jackson turns that object into JSON. A **DTO**, or data transfer object, defines the fields sent between the server and the browser.
5. `fetchResult()` parses JSON and returns `body.data` to the page for a normal wrapped success. The page sees `res.token`, for example, because the helper already removed the outer wrapper.

The response wrapper is `{ "success": true, "message": "Operation successful", "data": ..., "timestamp": "2026-12-07T10:15:00" }`. Login supplies its own success message. Null fields can be omitted. For a failed response, the helper throws a JavaScript error carrying the server message when available and the HTTP status. An unauthenticated protected request typically gets HTTP 401. The client clears the stale session and redirects to login when appropriate. HTTP 403 means the request failed an access check. [Response wrapper](../src/main/java/com/bachatgat/dto/ApiResponse.java) · [Exception mapping](../src/main/java/com/bachatgat/exception/GlobalExceptionHandler.java)

## 1. Select a person before login

**Request** `GET /api/auth/groups/{groupId}/members`. Substitute the selected group's internal ID. The request has no body or query parameters and works before login.

- **Frontend.** The group selection listener calls `loadGroupMembers(groupId)`. That function calls `api.getPublicGroupMembers(groupId)` the first time a group's list is needed on the page. `renderPersonOptions()` groups the entries by role. `createPersonOption()` displays a localized name, uses the member ID with fallbacks as the option value, and stores the login identifier in `data-username`. Selecting the option fills the username input.
- **Backend.** `AuthController.getPublicGroupMembers()` reads the path variable and calls `AuthService.getPublicGroupMembers()`. The service reads group data, includes a president option where applicable, loads active members for that group, and looks up linked user accounts for role and username information. It sorts the list by office-bearer role and then name. The lookup has no writes.
- **Return.** HTTP 200 with `data` as an array of `MemberDropdownDTO`. Each entry can include `id`, `memberId`, `registrationId`, `fullName`, `fullNameMr`, `fullNameHi`, `mobileNumber`, `hasLoginAccount`, `role`, `designation`, and `username`. The controller wraps an empty list as a successful response when the service finds no options. The page treats names and roles as selection metadata. The password check still takes place at login.

The group list and search that feed this picker are separate calls. `GET /api/auth/groups` supplies the initial choices, and `GET /api/auth/groups/search?q=...` handles typed search. [Login page](../src/main/resources/static/login.html#L587) · [Controller](../src/main/java/com/bachatgat/controller/AuthController.java#L38) · [Service](../src/main/java/com/bachatgat/service/AuthService.java#L141)

## 2. Sign in and receive a token

**Request** `POST /api/auth/login` with JSON. The password is required. The standard group login form sends all four values.

```json
{
  "username": "demo-member",
  "password": "<test-account-password>",
  "groupId": "example-group-id",
  "memberId": "EXAMPLE-M001"
}
```

The API client also defines `memberLogin(groupId, memberId, password)`, which calls the same URL without `username`. In that case the server uses the group and member selection to find the account. Direct identifier login without the group/person selection is reserved for Super Admin. The password flow in this section is the one wired to this form.

1. **Browser.** The submit listener stops the normal HTML form submit with `event.preventDefault()`. It reads the group, selected person, username, and password. It checks the required inputs, disables the Sign In button while the call is pending, and calls `api.login()`. The password travels in the HTTPS JSON request body.
2. **Controller.** `@RequestMapping("/api/auth")` and `@PostMapping("/login")` compose the URL. `@RequestBody` maps the JSON to `LoginRequest`. `@Valid` checks `@NotBlank` on the password. The controller passes the object to `authService.login(request)`.
3. **Account lookup.** When a username is present, the service uses `UserRepository.findByIdentifier()`, which delegates to Firestore-backed lookup. An identifier can match a stored username, email, mobile number, or member ID. That branch selects a candidate by password match and checks the supplied group against the account. The supplied `memberId` is required for group users in this branch. When username is omitted, the alternate branch resolves the account from the selection, using the member record to find a linked account if needed.
4. **Checks and token.** The service checks account status, referenced group and member records where applicable, and the password with BCrypt against its stored hash. After these checks `JwtTokenProvider.generateToken(user)` signs a JWT. A JWT is a signed ticket the browser can send back. It carries the username as the subject, account/group/member claims, issuer, and issue and expiry times. The repository default expiry is 15 minutes and runtime configuration can override it. The normal handler reads account data and issues a token.
5. **Return and redirect.** The controller returns HTTP 200 with `ApiResponse.ok("Login successful", response)`. `handleLoginSuccess()` stores the token via `api.setToken()` and user data via `Auth.setUser()` in local storage. First-login accounts go to `/first-login.html`. Other users go to the Super Admin, group admin, or member dashboard according to role/designation.

**Success example**

```json
{
  "success": true,
  "message": "Login successful",
  "data": {
    "token": "<issued-jwt>",
    "type": "Bearer",
    "userId": "example-user-id",
    "username": "demo-member",
    "fullName": "Demo Member",
    "fullNameMr": "Demo Member",
    "fullNameHi": "Demo Member",
    "role": "MEMBER",
    "designation": "MEMBER",
    "groupId": "example-group-id",
    "groupCode": "BG-EXAMPLE",
    "groupName": "Example Bachat Gat",
    "groupNameMr": "Example Bachat Gat",
    "groupNameHi": "Example Bachat Gat",
    "memberId": "EXAMPLE-M001",
    "preferredLanguage": "en",
    "firstLogin": false
  },
  "timestamp": "2026-12-07T10:15:00"
}
```

A blank password rejected by validation or malformed JSON returns HTTP 400. An invalid password or an account/group selection rejected by the service returns HTTP 401 with a message. The form catches the error and displays the message. Passwords and hashes are outside the response contract. [Submit handler](../src/main/resources/static/login.html#L425) · [AuthController](../src/main/java/com/bachatgat/controller/AuthController.java#L44) · [AuthService](../src/main/java/com/bachatgat/service/AuthService.java#L271) · [LoginResponse](../src/main/java/com/bachatgat/dto/LoginResponse.java)

### How the next request knows who you are

The browser includes the stored token in the `Authorization` header. `JwtAuthenticationFilter` validates the signature, issuer and expiry through `JwtTokenProvider`. It reads the username from the token and reloads the corresponding user through `CustomUserDetailsService`. Spring makes that user available as `@AuthenticationPrincipal UserPrincipal principal`. A **principal** is the server's representation of the signed-in user. For both `/api/me` routes below, the controller takes the member ID from that principal. There is no member ID in either GET request. The frontend redirect controls navigation, and Spring controls API access. [JWT filter](../src/main/java/com/bachatgat/security/JwtAuthenticationFilter.java) · [User lookup](../src/main/java/com/bachatgat/security/CustomUserDetailsService.java) · [Security configuration](../src/main/java/com/bachatgat/config/SecurityConfig.java)

## 3. Read the signed-in member's dashboard

**Request** `GET /api/me/dashboard` with `Authorization: Bearer <issued-jwt>`. There is no body or query parameter.

| Returned fields | Source and use |
| --- | --- |
| `memberName`, `memberId`, `groupName`, `registrationId`, `membershipStatus` | Member and group records supply identity and status. The page uses the name and IDs in the welcome area. |
| `myTotalSavings`, `myBachatSavings`, `myCurrentShare`, `myIncome` | Member savings/share fields. The service uses `overallSavingsBalance()` for total and subtracts credited income for the active-member Bachat breakdown. The dashboard shows total, Bachat and income separately. |
| `myPenalties`, `netFinancialPosition` | The service calculates current penalties using the collection history and rules. The net position comes from the member model and subtracts its stored loan outstanding and late-fee balances from overall savings. The two rows can use different penalty sources. |
| `monthlyBachatAmount`, `pendingCollection`, `nextBachatDueDate`, `bachatStarted` | Group settings, effective master data and monthly collection records. These support the payment display. |
| `activeLoanId`, `activeLoan`, `loanPaymentAvailable`, `myLoanAmount`, `myLoanOutstanding`, `myInterestRate`, `totalInterestPaid` | The active same-group loan supplies loan and payment details. Outstanding uses the loan's outstanding principal when present. The interest field is the monthly rate supplied by the service. |
| `nextPaymentAmount`, `nextPaymentDueDate`, `currentEmi`, `currentPrincipal`, `currentInterest`, `nextEmi`, `nextPrincipal`, `nextInterest`, `remainingTenure` | The active loan and its unpaid schedule supply due dates and amounts. Where a schedule exists, the first unpaid row drives next payment and the next row supplies the following installment breakdown. |
| `groupRemainingFunds`, `groupLoansDisbursed` | Group-level values from `GroupFundService`. All members in the group can receive the same values here. |
| `recentTransactions` | Up to ten transactions returned for the signed-in member. The page formats these for the transaction list. |

The page calls `loadUserDashboard()`, which calls `api.getUserDashboard(callback)`. The controller calls `DashboardService.getUserDashboard(memberId)` and returns the populated `DashboardUserDTO` inside `ApiResponse` with HTTP 200. The callback sends the returned object to `renderUserDashboard()`, which sets the text on the page and formats amounts as rupees. For example, after unwrapping, `d.myTotalSavings` goes into the element `u-total-savings`.

The callback-based dashboard call can reuse a session-scoped browser snapshot. The configured fresh window is 45 seconds and the maximum snapshot age is 5 minutes, bounded by token expiry. The UI can mark the display cached, refreshing, stale, or offline. A call without the callback does not opt into that display cache. Missing authentication returns 401, a signed-in account without a linked member ID gets 403, and a missing member record gets 404.

**Example return fields** `"data": { "memberName": "Demo Member", "myBachatSavings": 10000, "myIncome": 10000, "myTotalSavings": 20000, "myLoanOutstanding": 5000, "myPenalties": 0, "netFinancialPosition": 15000 }`. This is an excerpt with matching loan balances in both records. [Dashboard page](../src/main/resources/static/user/dashboard.html#L611) · [Dashboard service](../src/main/java/com/bachatgat/service/DashboardService.java#L165) · [Full DTO](../src/main/java/com/bachatgat/dto/DashboardUserDTO.java)

## 4. Read the signed-in member's statement

**Request** `GET /api/me/statement` with `Authorization: Bearer <issued-jwt>`. There is no body or query parameter.

The Savings page starts two requests in parallel using `Promise.all([api.getMySavings(), api.getMyStatement()])`. The separate `GET /api/me/savings` supplies the monthly collection table and paid/pending figures. The statement supplies the total savings balance, dividend totals, and transaction details. Both have to succeed for that render call.

`CurrentUserController.getMyStatement()` finds the member ID from the principal and calls `ReportService.getMemberStatement(memberId)`. The service loads the member, the member's group, collections through `CollectionService.getMemberHistory()`, and loans, transactions and adjustments through `FirestoreDataService`. It assembles a map with these exact keys.

| Key | What the server returns |
| --- | --- |
| `group` | The associated group record, when found |
| `member` | The member record as serialized by Jackson |
| `overallSavingsBalance` | The number returned by `member.overallSavingsBalance()` |
| `collections` | The member's collection history |
| `loans` | The member's loan records |
| `transactions` | The member's transactions |
| `adjustments` | The member's adjustment records |

The controller wraps the map and returns HTTP 200 JSON. The Savings renderer reads `statement.overallSavingsBalance` first, adds `member.totalLoanInterestReceived` and `member.totalOtherIncomeDistributed` for the income total, and filters `statement.transactions` for distribution rows. The endpoint includes loans and adjustments in the statement even though this renderer focuses on savings and income. Access errors follow the same 401/403/404 cases as Dashboard. [Savings page](../src/main/resources/static/user/savings.html#L192) · [Controller](../src/main/java/com/bachatgat/controller/CurrentUserController.java#L280) · [Report service](../src/main/java/com/bachatgat/service/ReportService.java#L389)

## Follow a request in the browser

On a local or test instance, open DevTools → **Network** → **Fetch/XHR**. Select a group, sign in with a test account, then open Dashboard and Savings. For each request, inspect **Headers** for the method, URL and status, **Payload** for the login fields, and **Response** for the JSON wrapper. The first exercise is to find `data.myTotalSavings` in the Dashboard response and follow it to `d.myTotalSavings` in the renderer. If Dashboard uses a recent snapshot, the dashboard can render before another network request appears. Avoid sharing captures containing credentials, tokens or member data.
