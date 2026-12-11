import { simpleCall, simpleDelCall, simplePostCall } from '../../utils/Action';
import { type FindingFacetCountsOutput, type FindingSearchInput, type SearchPaginationInput } from '../../utils/api-types';

const FINDING_URI = '/api/findings';

// The lists and the overview read none of the deprecated attributes, which are costly to compute:
// an empty list asks for none, while leaving it out would ask for all of them.
const searchBody = (searchPaginationInput: SearchPaginationInput): FindingSearchInput => ({
  ...searchPaginationInput,
  included_attribute_values: [],
});

export const fetchFinding = (findingId: string) => {
  return simpleCall(`${FINDING_URI}/${findingId}?included_attribute_values=`);
};

export const searchFindings = (searchPaginationInput: SearchPaginationInput) => {
  const data = searchBody(searchPaginationInput);
  const uri = `${FINDING_URI}/search`;
  return simplePostCall(uri, data);
};

export const searchFindingsForInjects = (injectId: string, searchPaginationInput: SearchPaginationInput) => {
  const data = searchBody(searchPaginationInput);
  const uri = `${FINDING_URI}/injects/${injectId}/search`;
  return simplePostCall(uri, data);
};

export const searchFindingsOnEndpoint = (endpointId: string, searchPaginationInput: SearchPaginationInput) => {
  const data = searchBody(searchPaginationInput);
  const uri = `${FINDING_URI}/endpoints/${endpointId}/search`;
  return simplePostCall(uri, data);
};

export const searchFindingsForSimulations = (simulationId: string, searchPaginationInput: SearchPaginationInput) => {
  const data = searchBody(searchPaginationInput);
  const uri = `${FINDING_URI}/exercises/${simulationId}/search`;
  return simplePostCall(uri, data);
};

export const searchFindingsForScenarios = (scenarioId: string, searchPaginationInput: SearchPaginationInput) => {
  const data = searchBody(searchPaginationInput);
  const uri = `${FINDING_URI}/scenarios/${scenarioId}/search`;
  return simplePostCall(uri, data);
};

// -- DELETE --

export const deleteFinding = (findingId: string) => {
  return simpleDelCall(`${FINDING_URI}/${findingId}`);
};

// Answers the ids of the findings deleted: an id unknown or outside the tenant is skipped.
export const bulkDeleteFindings = (findingIds: string[]): Promise<{ data: string[] }> => {
  return simplePostCall(`${FINDING_URI}/delete`, { finding_ids: findingIds });
};

// -- OCCURRENCES --

export const searchFindingOccurrences = (findingId: string, searchPaginationInput: SearchPaginationInput) => {
  const data = searchPaginationInput;
  const uri = `${FINDING_URI}/${findingId}/occurrences/search`;
  return simplePostCall(uri, data);
};

// -- FACETS --

export const fetchFindingFacetCounts = (searchPaginationInput: SearchPaginationInput): Promise<{ data: FindingFacetCountsOutput }> => {
  return simplePostCall(`${FINDING_URI}/facet-counts`, searchPaginationInput);
};
