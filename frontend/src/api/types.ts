export type { ApiErrorPayload } from './core/httpClient';

export interface AdminSession {
  username: string;
  displayName?: string;
  authenticated: boolean;
  tenantId?: string;
  authProvider?: string;
  roles?: string[];
  permissions?: string[];
}

export interface OidcProviderInfo {
  id: string;
  name: string;
  loginUrl: string;
}

export interface AuthProvidersResponse {
  localLoginEnabled: boolean;
  oidcProviders: OidcProviderInfo[];
  samlProviders?: OidcProviderInfo[];
}

export interface SamlIdpItem {
  id: string;
  registrationId: string;
  displayName: string;
  idpEntityId: string;
  idpSsoUrl: string;
  idpMetadataUrl?: string | null;
  certNotBefore?: string | null;
  certNotAfter?: string | null;
  hasSecondaryCert: boolean;
  spEntityId?: string | null;
  spAcsUrl: string;
  spMetadataUrl: string;
  loginUrl: string;
  attributeMappings: Record<string, string>;
  roleMappings: Record<string, string>;
  defaultRole: string;
  jitProvisioning: boolean;
  allowIdpInitiated: boolean;
  enabled: boolean;
  lastAuthError?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface SamlIdpPayload {
  displayName: string;
  idpEntityId: string;
  idpSsoUrl: string;
  idpMetadataUrl?: string;
  idpSigningCertPem: string;
  spEntityId?: string;
  attributeMappings?: Record<string, string>;
  roleMappings?: Record<string, string>;
  defaultRole?: string;
  jitProvisioning?: boolean;
  allowIdpInitiated?: boolean;
  enabled?: boolean;
}

export interface ScimTokenItem {
  id: string;
  name: string;
  tokenPrefix: string;
  status: 'ACTIVE' | 'REVOKED';
  expiresAt?: string | null;
  lastUsedAt?: string | null;
  revokedAt?: string | null;
  createdBy: string;
  createdAt: string;
}

export interface CreatedScimTokenResponse {
  token: ScimTokenItem;
  rawToken: string;
}

export interface UserSummaryItem {
  id: string;
  tenantId: string;
  username: string;
  email: string | null;
  displayName: string;
  authProvider: string;
  status: 'ACTIVE' | 'DISABLED';
  roles: string[];
  applicationIds: string[];
  createdAt: string;
  updatedAt: string;
}

export interface EnvironmentItem {
  id: string;
  name: string;
  createdAt: string;
}

export interface ApplicationItem {
  id: string;
  tenantId: string;
  name: string;
  serviceName: string;
  language: string;
  description?: string;
  status: 'ACTIVE' | 'ARCHIVED';
  environments: string[];
  createdAt: string;
  updatedAt: string;
}

export interface ApiKeySummary {
  id: string;
  label: string;
  keyPrefix: string;
  environmentName?: string | null;
  status: 'ACTIVE' | 'REVOKED';
  createdAt: string;
  lastUsedAt?: string | null;
  revokedAt?: string | null;
  expiresAt?: string | null;
}

export interface CreateApiKeyResponse {
  id: string;
  keyPrefix: string;
  rawKey: string;
  environmentName?: string | null;
  status: string;
  expiresAt?: string | null;
  createdAt: string;
}

export interface AgentInstanceItem {
  id: string;
  instanceId: string;
  environmentName: string;
  hostName: string;
  agentVersion: string;
  runtimeVersion: string;
  status: 'ONLINE' | 'STALE' | 'OFFLINE';
  lastHeartbeatAt: string;
  registeredAt: string;
}

export interface AgentConfig {
  versionEtag: string;
  samplingRate: number;
  slowRequestThresholdMs: number;
  captureSqlParameters: boolean;
  urlNormalizationRules: string[];
}

export interface FleetOverview {
  totalAgents: number;
  onlineAgents: number;
  staleAgents: number;
  offlineAgents: number;
  configFailures: number;
  byType: Record<string, number>;
  byProtocol: Record<string, number>;
}

export interface UnifiedFleetAgentItem {
  id: string;
  instanceUid: string;
  agentName: string;
  agentType: string;
  protocol: string;
  applicationId?: string | null;
  applicationName?: string | null;
  serviceIdentity?: string | null;
  environmentName?: string | null;
  hostName?: string | null;
  agentVersion?: string | null;
  runtimePlatform?: string | null;
  connectionStatus: string;
  healthStatus: string;
  configStatus: string;
  desiredConfigHash?: string | null;
  effectiveConfigHash?: string | null;
  lastConfigError?: string | null;
  lastSeenAt: string;
  registeredAt: string;
}

export interface UnifiedFleetAgentDetail extends UnifiedFleetAgentItem {
  healthDetail?: string | null;
  capabilities: Record<string, unknown>;
  desiredConfigYaml?: string | null;
  effectiveConfigYaml?: string | null;
  updatedAt: string;
}

export interface UnifiedFleetInventoryResponse {
  overview: FleetOverview;
  agents: UnifiedFleetAgentItem[];
}

export interface FleetRolloutTarget {
  id: string;
  fleetAgentId: string;
  instanceUid: string;
  waveNumber: number;
  cohortOrder: number;
  previousConfigHash?: string | null;
  targetStatus: string;
  lastError?: string | null;
  dispatchedAt?: string | null;
  verifiedAt?: string | null;
  rolledBackAt?: string | null;
}

export interface FleetRolloutSummary {
  id: string;
  name: string;
  agentType?: string | null;
  environmentId?: string | null;
  targetConfigHash: string;
  status: string;
  currentWave: number;
  wavePercentages: number[];
  healthThresholdPct: number;
  observationSeconds: number;
  autoRollback: boolean;
  totalTargets: number;
  healthyTargets: number;
  failedTargets: number;
  rolledBackTargets: number;
  validationError?: string | null;
  failureReason?: string | null;
  createdBy: string;
  waveStartedAt?: string | null;
  createdAt: string;
  updatedAt: string;
  completedAt?: string | null;
}

export interface FleetRolloutDetail extends FleetRolloutSummary {
  targetConfigYaml: string;
  targets: FleetRolloutTarget[];
}

export interface CreateFleetRolloutRequest {
  name: string;
  agentType?: string;
  configYaml: string;
  healthThresholdPct?: number;
  observationSeconds?: number;
  autoRollback?: boolean;
  startImmediately?: boolean;
}

export interface ServiceComparisonItem {
  previousRequestCount: number;
  previousErrorCount: number;
  previousErrorRate: number;
  previousAvgLatencyMs: number;
  previousP95LatencyMs: number;
  requestCountDeltaPct?: number | null;
  avgLatencyDeltaPct?: number | null;
  p95LatencyDeltaPct?: number | null;
  errorRateDeltaPctPoints?: number | null;
  available: boolean;
}

export interface SamplingMetadataItem {
  metricPopulation: string;
  metricSource: string;
  traceRetentionPolicy: string;
  headSampledPossible: boolean;
  inverseMultiplierApplied: boolean;
  resolutionUsed: string;
}

export interface ServiceSummaryItem {
  serviceName: string;
  environment: string;
  requestCount: number;
  errorCount: number;
  errorRate: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
  throughputSeries: number[];
  dayBefore?: ServiceComparisonItem | null;
  sampling?: SamplingMetadataItem | null;
}

export interface ServiceTimeSeriesPoint {
  timestamp: string;
  requestCount: number;
  errorCount: number;
  errorRate: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
}

export interface ServiceTimeSeriesResponse {
  serviceName: string;
  environment: string;
  bucketSeconds: number;
  points: ServiceTimeSeriesPoint[];
  dayBeforePoints: ServiceTimeSeriesPoint[];
  sampling?: SamplingMetadataItem | null;
}

export interface TraceSummaryItem {
  traceId: string;
  rootServiceName: string;
  rootSpanName: string;
  environment: string;
  startTime: string;
  durationMs: number;
  spanCount: number;
  errorCount: number;
  httpMethod?: string | null;
  httpRoute?: string | null;
  httpStatusCode?: string | null;
}

export interface TraceSearchResponse {
  items: TraceSummaryItem[];
  limit: number;
  offset: number;
}

export interface SpanEventItem {
  timestamp: string;
  name: string;
  attributes: Record<string, string>;
}

export interface SpanItem {
  spanId: string;
  parentSpanId: string;
  serviceName: string;
  spanName: string;
  spanKind: string;
  startTime: string;
  offsetMs: number;
  durationMs: number;
  statusCode: string;
  statusMessage?: string | null;
  resourceAttributes: Record<string, string>;
  spanAttributes: Record<string, string>;
  events: SpanEventItem[];
}

export interface TraceDetail {
  traceId: string;
  rootServiceName: string;
  rootSpanName: string;
  startTime: string;
  totalDurationMs: number;
  spanCount: number;
  errorCount: number;
  spans: SpanItem[];
}

export interface StackFrameItem {
  raw: string;
  className: string;
  methodName: string;
  fileName: string;
  lineNumber?: number | null;
  libraryFrame: boolean;
  culprit: boolean;
}

export interface ErrorOccurrenceItem {
  traceId: string;
  spanId: string;
  timestamp: string;
  serviceName: string;
  environment: string;
  spanName: string;
  message: string;
  httpMethod?: string | null;
  httpRoute?: string | null;
  httpStatusCode?: string | null;
}

export interface ErrorGroupSummaryItem {
  fingerprint: string;
  serviceName: string;
  environment: string;
  exceptionType: string;
  normalizedMessage: string;
  sampleMessage: string;
  culprit?: string | null;
  culpritStatus: 'IDENTIFIED' | 'INFERRED' | 'UNAVAILABLE';
  occurrenceCount: number;
  rollupErrorCount?: number;
  affectedTracesCount: number;
  firstSeen: string;
  lastSeen: string;
  latestTraceId?: string | null;
  trendSeries: number[];
}

export interface ErrorGroupSearchResponse {
  items: ErrorGroupSummaryItem[];
  limit: number;
  offset: number;
  rawScanCapped?: boolean;
  totalRollupErrors?: number;
}

export interface ErrorGroupDetail {
  fingerprint: string;
  serviceName: string;
  environment: string;
  exceptionType: string;
  normalizedMessage: string;
  sampleMessage: string;
  culprit?: string | null;
  culpritStatus: 'IDENTIFIED' | 'INFERRED' | 'UNAVAILABLE';
  occurrenceCount: number;
  affectedTracesCount: number;
  firstSeen: string;
  lastSeen: string;
  rawStacktrace?: string | null;
  stackFrames: StackFrameItem[];
  trendSeries: number[];
  occurrences: ErrorOccurrenceItem[];
}

export interface TopologyNodeItem {
  id: string;
  label: string;
  nodeType: 'SERVICE' | 'DATABASE' | 'CACHE' | 'MESSAGING' | 'EXTERNAL';
  environment: string;
  requestCount: number;
  errorCount: number;
  errorRate: number;
  rpm: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
  health: 'HEALTHY' | 'DEGRADED' | 'ERROR' | 'UNKNOWN';
}

export interface TopologyEdgeItem {
  id: string;
  source: string;
  target: string;
  environment: string;
  dependencyType: 'SERVICE' | 'DATABASE' | 'CACHE' | 'MESSAGING' | 'EXTERNAL';
  protocol: string;
  requestCount: number;
  errorCount: number;
  errorRate: number;
  rpm: number;
  avgLatencyMs: number;
  p95LatencyMs: number;
  health: 'HEALTHY' | 'DEGRADED' | 'ERROR' | 'UNKNOWN';
}

export interface TopologyGraphResponse {
  nodes: TopologyNodeItem[];
  edges: TopologyEdgeItem[];
  healthThresholds: string;
  sampling?: SamplingMetadataItem | null;
}

export interface QueryFilterItem {
  field: string;
  operator: 'EQ' | 'NEQ' | 'CONTAINS';
  value: string;
}

export interface QuerySpec {
  dataSource: 'SERVICE_RED' | 'ERROR_COUNTS' | 'JVM_METRICS';
  metric: string;
  aggregation: string;
  groupBy: string[];
  filters: QueryFilterItem[];
  from?: string;
  to?: string;
  resolution?: string;
  limit?: number;
}

export interface QuerySeriesItem {
  name: string;
  timestamps: string[];
  values: number[];
}

export interface QueryExecutionResponse {
  scalarValue?: number | null;
  series: QuerySeriesItem[];
  rows: Array<Record<string, unknown>>;
  explanation: string;
  executionMs: number;
  resolutionUsed: string;
  sampling?: SamplingMetadataItem | null;
}

export interface QueryMetadataResponse {
  dataSources: Array<{
    id: string;
    label: string;
    metrics: Array<{ id: string; label: string; unit: string; allowedAggregations: string[] }>;
    dimensions: string[];
  }>;
  operators: string[];
}

export type DashboardPanelType = 'KPI' | 'LINE' | 'AREA' | 'BAR' | 'TABLE' | 'TOP_N';

export interface DashboardPanelConfig {
  id: string;
  title: string;
  type: DashboardPanelType;
  x: number;
  y: number;
  w: number;
  h: number;
  query: QuerySpec;
}

export interface DashboardConfigPayload {
  defaultTimeRange?: string;
  panels: DashboardPanelConfig[];
}

export interface DashboardSummaryItem {
  id: string;
  name: string;
  description?: string | null;
  ownerUsername: string;
  visibility: 'PRIVATE' | 'TENANT';
  schemaVersion: number;
  panelCount: number;
  createdAt: string;
  updatedAt: string;
}

export interface DashboardDetailItem {
  id: string;
  tenantId: string;
  name: string;
  description?: string | null;
  ownerUsername: string;
  visibility: 'PRIVATE' | 'TENANT';
  schemaVersion: number;
  config: DashboardConfigPayload;
  createdAt: string;
  updatedAt: string;
}


export interface AuditEventItem {
  id: string;
  tenantId: string;
  action: string;
  resourceType: string;
  resourceId: string | null;
  actor: string;
  outcome: string;
  correlationId: string | null;
  details: Record<string, unknown> | null;
  createdAt: string;
}

export interface AuditPageItem {
  items: AuditEventItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface AlertSignalItem {
  id: string;
  label: string;
  unit: string;
  category: string;
  sourceTable: string;
  description: string;
}

export interface AlertRuleCreatePayload {
  name: string;
  description?: string;
  ruleType: 'THRESHOLD' | 'BASELINE';
  metric: string;
  serviceName?: string;
  environment?: string;
  aggregationWindowSeconds?: number;
  evaluationIntervalSeconds?: number;
  operator: 'GT' | 'GTE' | 'LT' | 'LTE' | 'EQ' | 'NEQ';
  threshold?: number;
  consecutiveBreaches?: number;
  baselineMethod?: 'EWMA' | 'Z_SCORE' | 'SEASONAL_HOURLY';
  baselineSensitivity?: number;
  baselineWindowHours?: number;
  minDataPoints?: number;
  severity: 'INFO' | 'WARNING' | 'CRITICAL';
  enabled?: boolean;
  cooldownSeconds?: number;
  notificationChannelIds?: string[];
}

export interface AlertRuleItem extends AlertRuleCreatePayload {
  id: string;
  aggregationWindowSeconds: number;
  evaluationIntervalSeconds: number;
  consecutiveBreaches: number;
  enabled: boolean;
  cooldownSeconds: number;
  notificationChannelIds: string[];
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface AlertInstanceItem {
  id: string;
  ruleId: string;
  ruleName: string;
  ruleType: string;
  metric: string;
  fingerprint: string;
  serviceName?: string | null;
  environment?: string | null;
  state: 'PENDING' | 'FIRING' | 'ACKNOWLEDGED' | 'RESOLVED' | 'SILENCED';
  severity: 'INFO' | 'WARNING' | 'CRITICAL';
  consecutiveBreaches: number;
  observedValue?: number | null;
  expectedBaseline?: number | null;
  deviation?: number | null;
  detectionMethod?: string | null;
  confidence?: string | null;
  summary?: string | null;
  firedAt?: string | null;
  acknowledgedAt?: string | null;
  acknowledgedBy?: string | null;
  resolvedAt?: string | null;
  silencedUntil?: string | null;
  lastEvaluatedAt: string;
  lastNotifiedAt?: string | null;
  reopenCount: number;
}

export interface AlertHistoryItem {
  id: string;
  ruleId: string;
  instanceId: string;
  eventType: string;
  fromState?: string | null;
  toState: string;
  actor: string;
  message?: string | null;
  observedValue?: number | null;
  expectedBaseline?: number | null;
  deviation?: number | null;
  createdAt: string;
}

export interface AlertEvaluationResultItem {
  ruleId: string;
  ruleName: string;
  status: string;
  instanceState?: string | null;
  observedValue?: number | null;
  expectedBaseline?: number | null;
  deviation?: number | null;
  detectionMethod?: string | null;
  confidence?: string | null;
  sampleCount: number;
  evaluationMs: number;
  message: string;
}

export interface BaselinePreviewItem {
  signal: string;
  serviceName?: string | null;
  environment?: string | null;
  warmingUp: boolean;
  observedValue?: number | null;
  expectedBaseline?: number | null;
  upperBound?: number | null;
  lowerBound?: number | null;
  deviationSigma?: number | null;
  sampleCount: number;
  detectionMethod: string;
  confidence?: string | null;
  series: Array<{ timestamp: string; value: number }>;
}

export interface NotificationChannelItem {
  id: string;
  name: string;
  channelType: 'WEBHOOK' | 'SLACK' | 'PAGERDUTY' | 'EMAIL' | 'ALERTMANAGER';
  targetMasked: string;
  enabled: boolean;
  rateLimitPerHour: number;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface NotificationDeliveryItem {
  id: string;
  instanceId?: string | null;
  channelId: string;
  channelType: string;
  status: 'SENT' | 'FAILED' | 'RATE_LIMITED' | 'SUPPRESSED';
  attemptCount: number;
  httpStatus?: number | null;
  errorMessage?: string | null;
  payloadSummary?: string | null;
  createdAt: string;
}

export interface RcaCandidateItem {
  nodeId: string;
  nodeType: string;
  classification: 'CONFIRMED_CAUSE' | 'LIKELY_UPSTREAM_CAUSE' | 'OBSERVED_CORRELATION';
  evidenceScore: number;
  onsetTime?: string | null;
  baselineP95Ms: number;
  peakP95Ms: number;
  baselineErrorRatePct: number;
  peakErrorRatePct: number;
  peakPendingConnections: number;
  evidenceBullets: string[];
  traceIds: string[];
  errorGroupFingerprints: string[];
  firingAlertIds: string[];
}

export interface RcaDeploymentCorrelationItem {
  deploymentId: string;
  serviceName: string;
  environment: string;
  version: string;
  status: string;
  deployedAt: string;
  classification: string;
  summary: string;
}

export interface RcaProfilingHotspotItem {
  functionName: string;
  selfValue: number;
  totalValue: number;
  pctOfTotal: number;
}

export interface RcaProfilingEvidenceItem {
  serviceName: string;
  profileType: string;
  totalSamples: number;
  fromMs: number;
  toMs: number;
  correlationStrength: string;
  summary: string;
  limitations: string;
  topHotspots: RcaProfilingHotspotItem[];
}

export interface RcaAnalysisItem {
  targetService: string;
  environment?: string | null;
  from: string;
  to: string;
  causalChainSummary: string;
  candidates: RcaCandidateItem[];
  totalNodesAnalyzed: number;
  firingAlertsCorrelated: number;
  analysisMs: number;
  deploymentCorrelations?: RcaDeploymentCorrelationItem[];
  profilingEvidence?: RcaProfilingEvidenceItem[];
}

export interface HostSummaryItem {
  hostName: string;
  cpuUtilizationPct: number;
  memoryUtilizationPct: number;
  load1m: number;
  load5m: number;
  load15m: number;
  diskIoBytes: number;
  networkIoBytes: number;
  networkErrors: number;
  processCount: number | null;
  containerCount: number;
  services: string[];
  lastSeen: string;
}

export interface InfraMetricPointItem {
  timestamp: string;
  metricName: string;
  avgValue: number;
  minValue: number;
  maxValue: number;
}

export interface ContainerSummaryItem {
  containerId: string;
  containerName: string;
  hostName: string;
  imageName: string;
  cpuUtilizationPct: number;
  memoryPercent: number;
  memoryUsageBytes: number;
  memoryLimitBytes: number;
  rxBytes: number;
  txBytes: number;
  droppedPackets: number;
  serviceName?: string | null;
  lastSeen: string;
}

export interface InfraServiceLinkItem {
  serviceName: string;
  hostName: string;
  containerId: string;
  containerName: string;
}

export interface InfraTopologyItem {
  hosts: HostSummaryItem[];
  containers: ContainerSummaryItem[];
  serviceLinks: InfraServiceLinkItem[];
}

export interface LogRecordItem {
  timestamp: string;
  traceId: string;
  spanId: string;
  severityText: string;
  severityNumber: number;
  serviceName: string;
  environment: string;
  hostName: string;
  containerName: string;
  body: string;
  resourceAttributes: Record<string, string>;
  logAttributes: Record<string, string>;
}

export interface LogSearchResponseItem {
  logs: LogRecordItem[];
  totalCount: number;
  nextOffset: number;
  hasMore: boolean;
}

export interface LogHistogramBucketItem {
  bucket: string;
  traceCount: number;
  debugCount: number;
  infoCount: number;
  warnCount: number;
  errorCount: number;
  fatalCount: number;
}

export interface RumVitalSummaryItem {
  vitalName: string;
  p75Value: number;
  avgValue: number;
  sampleCount: number;
  goodPct: number;
  poorPct: number;
  rating: string;
}

export interface RumTimeseriesPointItem {
  bucket: string;
  pageViews: number;
  jsErrors: number;
  lcpP75Ms: number;
  inpP75Ms: number;
  clsP75: number;
}

export interface RumBreakdownItem {
  name: string;
  count: number;
  sharePct: number;
}

export interface RumOverviewItem {
  appName: string;
  environment: string;
  pageViews: number;
  jsErrors: number;
  jsErrorRatePct: number;
  vitals: RumVitalSummaryItem[];
  timeseries: RumTimeseriesPointItem[];
  browsers: RumBreakdownItem[];
  devices: RumBreakdownItem[];
}

export interface RumRoutePerformanceItem {
  route: string;
  pageViews: number;
  lcpP75Ms: number;
  inpP75Ms: number;
  clsP75: number;
  ttfbAvgMs: number;
  jsErrors: number;
}

export interface RumErrorSummaryItem {
  errorMessage: string;
  route: string;
  browserName: string;
  occurrences: number;
  lastSeen: string;
  sampleTraceId?: string | null;
}

export interface JvmServiceOptionItem {
  serviceName: string;
  environments: string[];
}

export interface JvmSummaryItem {
  heapUsedBytes: number | null;
  heapCommittedBytes: number | null;
  heapMaxBytes: number | null;
  nonHeapUsedBytes: number | null;
  memoryUtilizationPct: number | null;
  gcPauseCount: number | null;
  gcPauseAvgMs: number | null;
  gcPauseP95Ms: number | null;
  liveThreads: number | null;
  daemonThreads: number | null;
  nonDaemonThreads: number | null;
  processCpuUtilizationPct: number | null;
  cpuCount: number | null;
  loadedClasses: number | null;
  hikariActiveConnections: number | null;
  hikariIdleConnections: number | null;
  hikariPendingThreads: number | null;
  hikariConnectionTimeouts: number | null;
  tomcatBusyThreads: number | null;
  tomcatCurrentThreads: number | null;
  tomcatMaxThreads: number | null;
  tomcatCurrentConnections: number | null;
}

export interface JvmTimeseriesPointItem {
  timestamp: string;
  heapUsedMb: number | null;
  heapCommittedMb: number | null;
  nonHeapUsedMb: number | null;
  gcPauseAvgMs: number | null;
  gcCount: number | null;
  liveThreads: number | null;
  cpuPct: number | null;
  hikariActive: number | null;
  hikariIdle: number | null;
  hikariPending: number | null;
  tomcatBusy: number | null;
  tomcatCurrent: number | null;
}

export interface JvmOverviewItem {
  serviceName: string;
  environment: string;
  sampleCount: number;
  summary: JvmSummaryItem;
  timeseries: JvmTimeseriesPointItem[];
}

export type DbEngine =
  | 'POSTGRESQL'
  | 'MYSQL'
  | 'MARIADB'
  | 'REDIS'
  | 'ORACLE'
  | 'SQLSERVER'
  | 'MONGODB';

export interface DbTargetItem {
  id: string;
  engine: DbEngine;
  displayName: string;
  host: string;
  port: number;
  databaseName: string;
  username: string;
  hasPassword: boolean;
  targetMasked: string;
  scrapeIntervalSec: number;
  enabled: boolean;
  tlsEnabled?: boolean;
  profilingOptIn?: boolean;
  lastScrapeAt?: string | null;
  lastScrapeStatus: string;
  lastScrapeError?: string | null;
  permissionWarnings?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface CreateDbTargetPayload {
  engine: DbEngine;
  displayName: string;
  host: string;
  port: number;
  databaseName?: string;
  username?: string;
  password?: string;
  scrapeIntervalSec?: number;
  enabled?: boolean;
  tlsEnabled?: boolean;
  profilingOptIn?: boolean;
}

export interface UpdateDbTargetPayload {
  displayName?: string;
  host?: string;
  port?: number;
  databaseName?: string;
  username?: string;
  password?: string;
  scrapeIntervalSec?: number;
  enabled?: boolean;
}

export interface DbConnectionTestResult {
  connected: boolean;
  message: string;
  latencyMs: number;
}

export interface DbmTimeseriesPointItem {
  timestamp: string;
  metricName: string;
  value: number;
}

export interface DbmOverviewItem {
  targetId: string;
  engine: string;
  latestMetrics: Record<string, number>;
  timeseries: DbmTimeseriesPointItem[];
}

export interface DbmQuerySummaryItem {
  queryId: string;
  normalizedSql: string;
  totalCalls: number;
  totalTimeMs: number;
  meanTimeMs: number;
  totalRows: number;
  lastSeen: string;
}

export interface DbmSessionItem {
  pid: string;
  username: string;
  state: string;
  waitEvent: string;
  blockingPid: string;
  durationMs: number;
  queryId: string;
  normalizedSql: string;
  traceId: string;
  timestamp: string;
}

export interface WaitStateSummaryItem {
  waitEvent: string;
  waitCategory: string;
  sessionCount: number;
  blockedCount: number;
  totalDurationMs: number;
  maxDurationMs: number;
}

export interface LockChainNode {
  pid: string;
  username: string;
  state: string;
  waitEvent: string;
  waitCategory: string;
  blockingPid: string;
  durationMs: number;
  queryId: string;
  normalizedSql: string;
  traceId: string;
  isRootBlocker: boolean;
  blockedSessionsCount: number;
}

export interface LockChainEdge {
  blockerPid: string;
  blockedPid: string;
  waitEvent: string;
}

export interface DbLockAndWaitInvestigationResponse {
  targetId: string;
  engine: string;
  displayName: string;
  explainOptIn: boolean;
  capabilityNote?: string | null;
  waitStates: WaitStateSummaryItem[];
  nodes: LockChainNode[];
  edges: LockChainEdge[];
  rootBlockerCount: number;
  blockedSessionCount: number;
}

export interface DbmTraceSpanLink {
  traceId: string;
  spanId: string;
  serviceName: string;
  spanName: string;
  dbSystem: string;
  dbStatement: string;
  durationMs: number;
  correlationType: string;
  timestamp: string;
}

export interface TraceToSqlCorrelationResponse {
  targetId: string;
  queryId: string;
  normalizedSql: string;
  traces: DbmTraceSpanLink[];
}

export interface SafeExplainResponse {
  targetId: string;
  engine: string;
  sqlHash: string;
  explainPlan: string;
  elapsedMs: number;
  executedAt: string;
}

export type SyntheticMonitorType = 'HTTP' | 'BROWSER';

export interface SyntheticMonitorItem {
  id: string;
  name: string;
  monitorType: SyntheticMonitorType;
  targetUrl: string;
  httpMethod: string;
  hasCustomHeaders: boolean;
  scheduleIntervalSec: number;
  timeoutMs: number;
  assertions: Record<string, unknown>;
  enabled: boolean;
  lastRunAt?: string | null;
  lastStatus: string;
  lastLatencyMs?: number | null;
  lastError?: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface CreateSyntheticMonitorPayload {
  name: string;
  monitorType: SyntheticMonitorType;
  targetUrl: string;
  httpMethod?: 'GET' | 'POST';
  headers?: Record<string, string>;
  requestBody?: string;
  scheduleIntervalSec?: number;
  timeoutMs?: number;
  assertions?: Record<string, unknown>;
  enabled?: boolean;
}

export interface UpdateSyntheticMonitorPayload {
  name?: string;
  targetUrl?: string;
  httpMethod?: 'GET' | 'POST';
  scheduleIntervalSec?: number;
  timeoutMs?: number;
  assertions?: Record<string, unknown>;
  enabled?: boolean;
}

export interface SyntheticRunItem {
  runId: string;
  monitorId: string;
  monitorName: string;
  monitorType: SyntheticMonitorType;
  targetUrl: string;
  status: string;
  failureCategory: string;
  latencyMs: number;
  httpStatus: number;
  stepDiagnostics: string;
  consoleErrors: string;
  traceId: string;
  timestamp: string;
}

export interface WaitStateSummaryItem {
  waitEvent: string;
  waitCategory: string;
  sessionCount: number;
  blockedCount: number;
  totalDurationMs: number;
  maxDurationMs: number;
}

export interface LockChainNode {
  pid: string;
  username: string;
  state: string;
  waitEvent: string;
  waitCategory: string;
  blockingPid: string;
  durationMs: number;
  queryId: string;
  normalizedSql: string;
  traceId: string;
  isRootBlocker: boolean;
  blockedSessionsCount: number;
}

export interface LockChainEdge {
  blockerPid: string;
  blockedPid: string;
  waitEvent: string;
}

export interface DbLockAndWaitInvestigationResponse {
  targetId: string;
  engine: string;
  displayName: string;
  explainOptIn: boolean;
  capabilityNote?: string | null;
  waitStates: WaitStateSummaryItem[];
  nodes: LockChainNode[];
  edges: LockChainEdge[];
  rootBlockerCount: number;
  blockedSessionCount: number;
}

export interface DbmTraceSpanLink {
  traceId: string;
  spanId: string;
  serviceName: string;
  spanName: string;
  dbSystem: string;
  dbStatement: string;
  durationMs: number;
  correlationType: string;
  timestamp: string;
}

export interface TraceToSqlCorrelationResponse {
  targetId: string;
  queryId: string;
  normalizedSql: string;
  traces: DbmTraceSpanLink[];
}

export interface SafeExplainResponse {
  targetId: string;
  engine: string;
  sqlHash: string;
  explainPlan: string;
  elapsedMs: number;
  executedAt: string;
}

export interface SyntheticMonitorStatsItem {
  monitorId: string;
  totalRuns: number;
  passedRuns: number;
  failedRuns: number;
  uptimePct: number | null;
  p95LatencyMs: number | null;
  recentRuns: SyntheticRunItem[];
}

export type SloHealthState = 'HEALTHY' | 'BUDGET_AT_RISK' | 'BUDGET_EXHAUSTED' | 'INSUFFICIENT_DATA' | 'DISABLED';

export interface SloCreatePayload {
  name: string;
  description?: string;
  applicationId?: string | null;
  serviceName: string;
  environment?: string;
  sliType: string;
  evaluationWindowDays: 7 | 28 | 30;
  targetPercentage: number;
  latencyThresholdMs?: number | null;
  throughputMinRpm?: number | null;
  customMetricName?: string | null;
  customMetricOperator?: string | null;
  customMetricThreshold?: number | null;
  filterHttpRoute?: string | null;
  burnRatePolicy?: string;
  fastBurnThreshold?: number;
  slowBurnThreshold?: number;
  minSampleRequests?: number;
  severity?: 'INFO' | 'WARNING' | 'CRITICAL';
  enabled?: boolean;
}

export interface SloItem {
  id: string;
  applicationId?: string | null;
  name: string;
  description?: string | null;
  serviceName: string;
  environment: string;
  sliType: string;
  evaluationWindowDays: number;
  targetPercentage: number;
  latencyThresholdMs?: number | null;
  throughputMinRpm?: number | null;
  customMetricName?: string | null;
  burnRatePolicy: string;
  fastBurnThreshold: number;
  slowBurnThreshold: number;
  minSampleRequests: number;
  severity: string;
  linkedAlertRuleId?: string | null;
  enabled: boolean;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface ErrorBudgetItem {
  totalBudgetPercent: number;
  consumedBudgetPercent: number | null;
  remainingBudgetPercent: number | null;
  budgetConsumptionRatioPercent: number | null;
  totalSamples: number;
  badSamples: number;
  goodSamples: number;
  currentSliPercent: number | null;
  sufficientData: boolean;
}

export interface BurnRateWindowPairItem {
  label: string;
  shortWindowMinutes: number;
  longWindowMinutes: number;
  shortBurnRate: number | null;
  longBurnRate: number | null;
  threshold: number;
  breaching: boolean;
  shortSamples: number;
  longSamples: number;
}

export interface SloStatusItem {
  slo: SloItem;
  healthState: SloHealthState;
  alertState: string;
  errorBudget: ErrorBudgetItem;
  currentBurnRate: number | null;
  burnWindows: BurnRateWindowPairItem[];
  evaluatedAt: string;
  explanation: string;
}

export interface SloHistoryPointItem {
  timestamp: string;
  totalSamples: number;
  badSamples: number;
  sliPercent: number | null;
  burnRate: number | null;
}

export interface SloHistoryItem {
  sloId: string;
  windowDays: number;
  points: SloHistoryPointItem[];
}

export interface DeploymentMarkerPayload {
  serviceName: string;
  environment?: string;
  version: string;
  deploymentId?: string;
  idempotencyKey?: string;
  status: 'STARTED' | 'COMPLETED' | 'FAILED' | 'ROLLED_BACK';
  source?: string;
  commitSha?: string;
  releaseNotes?: string;
  deployedAt?: string;
}

export interface DeploymentMarkerItem {
  id: string;
  applicationId?: string | null;
  serviceName: string;
  environment: string;
  version: string;
  deploymentId: string;
  idempotencyKey: string;
  status: string;
  source: string;
  commitSha?: string | null;
  releaseNotes?: string | null;
  deployedAt: string;
  createdBy: string;
  createdAt: string;
  deduplicated: boolean;
}

export interface WindowMetricsItem {
  from: string;
  to: string;
  requestCount: number;
  errorCount: number;
  requestRateRpm: number;
  errorRatePct: number;
  p50Ms: number | null;
  p95Ms: number | null;
  p99Ms: number | null;
  versions: string[];
}

export interface DeploymentRegressionItem {
  deployment: DeploymentMarkerItem;
  comparisonWindowMinutes: number;
  classification: string;
  summary: string;
  before: WindowMetricsItem;
  after: WindowMetricsItem;
  errorRateDeltaPct: number | null;
  p95DeltaMs: number | null;
  p99DeltaMs: number | null;
  requestRateDeltaPct: number | null;
  overlappingDeploymentsDetected: boolean;
}

export interface ProfilingStatusItem {
  enabled: boolean;
  available: boolean;
  message: string;
}

export interface ProfilingTypeEntry {
  ID: string;
  name: string;
  sampleType: string;
  sampleUnit: string;
  periodType: string;
  periodUnit: string;
}

export interface PyroscopeFlamegraphPayload {
  names?: string[];
  levels?: number[][];
  total?: number;
  maxSelf?: number;
}

export interface PyroscopeFlamegraphResponse {
  flamegraph?: PyroscopeFlamegraphPayload;
  flamebearer?: PyroscopeFlamegraphPayload;
}

export interface ProfileMoverItem {
  functionName: string;
  baselineSelf: number;
  comparisonSelf: number;
  deltaSelf: number;
  baselinePct: number;
  comparisonPct: number;
  deltaPctPoints: number;
  direction: 'INCREASED' | 'DECREASED' | 'UNCHANGED';
}

export interface TraceProfileCorrelationItem {
  serviceName: string;
  environment?: string | null;
  profileType: string;
  traceId?: string | null;
  spanId?: string | null;
  fromMs: number;
  toMs: number;
  correlationMode: 'EXACT_SPAN' | 'TEMPORAL_WINDOW' | 'UNAVAILABLE';
  correlationLabel: string;
  explanation: string;
  totalSamples: number;
  topHotspots: RcaProfilingHotspotItem[];
  flamegraph?: PyroscopeFlamegraphResponse | null;
}

export interface ProfileComparisonItem {
  serviceName: string;
  environment?: string | null;
  profileType: string;
  baselineFromMs: number;
  baselineToMs: number;
  comparisonFromMs: number;
  comparisonToMs: number;
  baselineAvailable: boolean;
  comparisonAvailable: boolean;
  baselineTotal: number;
  comparisonTotal: number;
  deltaTotal: number;
  deltaPct: number | null;
  explanation: string;
  topMovers: ProfileMoverItem[];
  diff?: PyroscopeFlamegraphResponse | null;
}

export interface DeploymentProfileComparisonItem {
  serviceName: string;
  environment?: string | null;
  profileType: string;
  deployedAt: string;
  windowMinutes: number;
  classification: string;
  disclaimer: string;
  comparison: ProfileComparisonItem;
}
