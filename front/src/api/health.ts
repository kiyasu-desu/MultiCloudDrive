import { getJson } from './http'

export interface HealthStatus {
  status: string
  database: string
  service: string
  version: string
}

export function fetchHealth(): Promise<HealthStatus> {
  return getJson<HealthStatus>('/health')
}
