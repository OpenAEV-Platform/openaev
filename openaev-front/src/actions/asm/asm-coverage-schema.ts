import { schema } from 'normalizr';

import { scenario } from '../scenarios/scenario-schema';

// AsmCoverageRequestOutput wraps the created scenario: normalizing it stores the scenario in the
// 'scenarios' entities and leaves its id in result.asm_coverage_request_output_scenario.
export const asmCoverageRequest = new schema.Object({ asm_coverage_request_output_scenario: scenario });
