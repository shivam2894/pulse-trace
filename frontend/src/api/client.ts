export * from './types';

import { authAndAdminApi } from './domains/authAndAdmin';
import { profilingAndFleetApi } from './domains/profilingAndFleet';
import { telemetryApi } from './domains/telemetry';
import { dbmApi } from './domains/dbm';
import { alertingAndSloApi } from './domains/alertingAndSlo';

export const apiClient = {
  ...authAndAdminApi,
  ...profilingAndFleetApi,
  ...telemetryApi,
  ...dbmApi,
  ...alertingAndSloApi,
};
