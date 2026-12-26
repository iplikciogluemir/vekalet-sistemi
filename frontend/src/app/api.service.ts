import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpHeaders, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import {
  AuditEvent,
  AuthorityCheckResponse,
  AuthResponse,
  CreateDelegationRequest,
  DelegationView,
  GraphSnapshot,
  LoginRequest,
  MfaSetupResponse,
  OrganizationSummary,
  ProtectedActionResponse,
  RegisterRequest,
  UserSummary,
  WelcomeInfo,
} from './models';

@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);
  private readonly base = '/api';

  private authHeaders(token: string): HttpHeaders {
    return new HttpHeaders({ Authorization: `Bearer ${token}` });
  }

  welcome(): Observable<WelcomeInfo> {
    return this.http.get<WelcomeInfo>(`${this.base}/welcome`);
  }

  login(payload: LoginRequest): Observable<AuthResponse> {
    return this.http.post<AuthResponse>(`${this.base}/auth/login`, payload);
  }

  register(payload: RegisterRequest): Observable<AuthResponse> {
    return this.http.post<AuthResponse>(`${this.base}/auth/register`, payload);
  }

  refresh(refreshToken: string): Observable<AuthResponse> {
    return this.http.post<AuthResponse>(`${this.base}/auth/refresh`, { refreshToken });
  }

  logout(token: string): Observable<void> {
    return this.http.post<void>(`${this.base}/auth/logout`, {}, { headers: this.authHeaders(token) });
  }

  changePassword(token: string, currentPassword: string, newPassword: string): Observable<void> {
    return this.http.post<void>(
      `${this.base}/auth/change-password`,
      { currentPassword, newPassword },
      { headers: this.authHeaders(token) }
    );
  }

  setupMfa(token: string): Observable<MfaSetupResponse> {
    return this.http.post<MfaSetupResponse>(`${this.base}/auth/mfa/setup`, {}, { headers: this.authHeaders(token) });
  }

  enableMfa(token: string, totpCode: string): Observable<UserSummary> {
    return this.http.post<UserSummary>(
      `${this.base}/auth/mfa/enable`,
      { totpCode },
      { headers: this.authHeaders(token) }
    );
  }

  disableMfa(token: string, password: string, totpCode: string): Observable<UserSummary> {
    return this.http.post<UserSummary>(
      `${this.base}/auth/mfa/disable`,
      { password, totpCode },
      { headers: this.authHeaders(token) }
    );
  }

  requestPasswordReset(email: string): Observable<{ message: string }> {
    return this.http.post<{ message: string }>(`${this.base}/auth/password-reset/request`, { email });
  }

  confirmPasswordReset(token: string, newPassword: string): Observable<void> {
    return this.http.post<void>(`${this.base}/auth/password-reset/confirm`, { token, newPassword });
  }

  me(token: string): Observable<UserSummary> {
    return this.http.get<UserSummary>(`${this.base}/auth/me`, { headers: this.authHeaders(token) });
  }

  currentOrganization(token: string): Observable<OrganizationSummary> {
    return this.http.get<OrganizationSummary>(`${this.base}/organizations/current`, {
      headers: this.authHeaders(token),
    });
  }

  listUsers(token: string): Observable<UserSummary[]> {
    return this.http.get<UserSummary[]>(`${this.base}/users`, { headers: this.authHeaders(token) });
  }

  listDelegations(token: string): Observable<DelegationView[]> {
    return this.http.get<DelegationView[]>(`${this.base}/delegations`, { headers: this.authHeaders(token) });
  }

  createDelegation(token: string, payload: CreateDelegationRequest): Observable<DelegationView> {
    return this.http.post<DelegationView>(`${this.base}/delegations`, payload, {
      headers: this.authHeaders(token),
    });
  }

  approveDelegation(token: string, delegationId: string): Observable<DelegationView> {
    return this.http.post<DelegationView>(
      `${this.base}/delegations/${delegationId}/approve`,
      {},
      { headers: this.authHeaders(token) }
    );
  }

  rejectDelegation(token: string, delegationId: string, reason: string): Observable<DelegationView> {
    return this.http.post<DelegationView>(
      `${this.base}/delegations/${delegationId}/reject`,
      { reason },
      { headers: this.authHeaders(token) }
    );
  }

  revokeDelegation(token: string, delegationId: string, reason?: string): Observable<DelegationView> {
    let params = new HttpParams();
    if (reason) params = params.set('reason', reason);
    return this.http.delete<DelegationView>(`${this.base}/delegations/${delegationId}`, {
      headers: this.authHeaders(token),
      params,
    });
  }

  checkAuthority(token: string, userId?: number, at?: string): Observable<AuthorityCheckResponse> {
    let params = new HttpParams();
    if (userId != null) params = params.set('userId', String(userId));
    if (at) params = params.set('at', at);
    return this.http.get<AuthorityCheckResponse>(`${this.base}/delegations/check`, {
      headers: this.authHeaders(token),
      params,
    });
  }

  graphSnapshot(token: string): Observable<GraphSnapshot> {
    return this.http.get<GraphSnapshot>(`${this.base}/delegations/graph`, { headers: this.authHeaders(token) });
  }

  executeProtectedAction(
    token: string,
    actionName: string,
    targetResource: string
  ): Observable<ProtectedActionResponse> {
    return this.http.post<ProtectedActionResponse>(
      `${this.base}/delegations/protected-action`,
      { actionName, targetResource },
      { headers: this.authHeaders(token) }
    );
  }

  recentAudit(token: string, limit = 20): Observable<AuditEvent[]> {
    return this.http.get<AuditEvent[]>(`${this.base}/audit/recent`, {
      headers: this.authHeaders(token),
      params: new HttpParams().set('limit', String(limit)),
    });
  }

  exportAuditCsv(token: string): Observable<string> {
    return this.http.get(`${this.base}/audit/export`, {
      headers: this.authHeaders(token),
      responseType: 'text',
    });
  }

  adminChangeRole(token: string, userId: number, role: string, reason: string): Observable<UserSummary> {
    return this.http.patch<UserSummary>(
      `${this.base}/admin/users/${userId}/role`,
      { role, reason },
      { headers: this.authHeaders(token) }
    );
  }

  adminChangeStatus(token: string, userId: number, enabled: boolean, reason: string): Observable<UserSummary> {
    return this.http.patch<UserSummary>(
      `${this.base}/admin/users/${userId}/status`,
      { enabled, reason },
      { headers: this.authHeaders(token) }
    );
  }

  adminForceLogout(token: string, userId: number): Observable<UserSummary> {
    return this.http.post<UserSummary>(
      `${this.base}/admin/users/${userId}/force-logout`,
      {},
      { headers: this.authHeaders(token) }
    );
  }

  adminResetMfa(token: string, userId: number): Observable<UserSummary> {
    return this.http.post<UserSummary>(
      `${this.base}/admin/users/${userId}/mfa-reset`,
      {},
      { headers: this.authHeaders(token) }
    );
  }

  adminReconcileGraph(token: string): Observable<Record<string, number>> {
    return this.http.post<Record<string, number>>(
      `${this.base}/admin/graph/reconcile`,
      {},
      { headers: this.authHeaders(token) }
    );
  }
}
