export type RoleName = 'ADMIN' | 'TEAM_LEAD' | 'PO' | 'USER';

export interface WelcomeInfo {
  message: string;
  project: string;
  javaVersion: string;
  virtualThreadsEnabled: boolean;
  timestamp: string;
}

export interface UserSummary {
  id: number;
  username: string;
  firstName: string;
  lastName: string;
  fullName: string;
  email: string;
  role: RoleName;
  roleDisplayName: string;
  organizationId: number;
  teamId: number | null;
  enabled: boolean;
  mfaEnabled: boolean;
  authzVersion: number;
  createdAt: string;
}

export interface AuthResponse {
  token: string;
  refreshToken: string;
  tokenType: string;
  user: UserSummary;
}

export interface RegisterRequest {
  username: string;
  firstName: string;
  lastName: string;
  email: string;
  password: string;
}

export interface LoginRequest {
  username: string;
  password: string;
  totpCode?: string;
}

export interface MfaSetupResponse {
  secret: string;
  otpAuthUri: string;
  recoveryCodes: string[];
}

export interface OrganizationSummary {
  id: number;
  code: string;
  name: string;
  active: boolean;
  approvalRequired: boolean;
  maxDelegationDays: number;
  teams: { id: number; code: string; name: string }[];
}

export interface CreateDelegationRequest {
  toUserId: number;
  startDate: string;
  endDate: string;
  reason: string;
}

export interface DelegationView {
  delegationId: string;
  fromUserId: number;
  fromUsername: string;
  fromFullName: string;
  fromRole: string;
  toUserId: number;
  toUsername: string;
  toFullName: string;
  toRole: string;
  startDate: string;
  endDate: string;
  reason: string;
  storedStatus: string;
  effectiveStatus: 'ACTIVE' | 'SCHEDULED' | 'EXPIRED' | 'REVOKED' | 'PENDING_APPROVAL' | 'REJECTED' | string;
  createdAt: string;
  organizationId?: number;
  approvalStatus?: string;
  approverUsername?: string | null;
  decidedAt?: string | null;
  rejectionReason?: string | null;
}

export interface AuthorityCheckResponse {
  userId: number;
  username: string;
  fullName: string;
  role: RoleName;
  checkedAt: string;
  hasActiveDelegation: boolean;
  hasTeamLeadAuthority: boolean;
  authoritySource: 'DIRECT_ROLE' | 'DELEGATED_AUTHORITY' | 'NONE' | string;
  activeDelegations: DelegationView[];
  authorityChains: string[][];
}

export interface GraphNode {
  userId: number;
  username: string;
  fullName: string;
  role: string;
}

export interface GraphEdge {
  delegationId: string;
  fromUserId: number;
  toUserId: number;
  startDate: string;
  endDate: string;
  reason: string;
  effectiveStatus: string;
}

export interface GraphSnapshot {
  nodes: GraphNode[];
  edges: GraphEdge[];
  neo4jConnected: boolean;
}

export interface ProtectedActionResponse {
  authorized: boolean;
  executedBy: string;
  role: RoleName;
  authoritySource: string;
  actionName: string;
  targetResource: string;
  message: string;
  executedAt: string;
}

export interface AuditEvent {
  id: string;
  eventType: string;
  outcome: string;
  actorUsername: string;
  targetUsername: string | null;
  summary: string;
  details: Record<string, unknown>;
  timestamp: string;
}
