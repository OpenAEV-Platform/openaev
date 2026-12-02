import { describe, expect, it, vi } from 'vitest';

import { CreateInjectorContractComponent } from '../../../../../../admin/components/integrations/injectors/injector_contracts/CreateInjectorContract';

const TEMPLATE_ID = 'd02e9132-b9d0-4daa-b3b1-4b9871f8472c';

describe('CreateInjectorContract', () => {
  describe('onSubmit', () => {
    it('given_aTemplateContract_should_storeTheNewContractIdInTheCopiedContent', async () => {
      // Arrange
      const addInjectorContract = vi.fn().mockResolvedValue({});
      const component = new CreateInjectorContractComponent({
        injector: {
          injector_id: 'injector-id',
          injector_name: 'Manual',
        },
        injectorContracts: [{
          injector_contract_id: TEMPLATE_ID,
          injector_contract_content: JSON.stringify({
            contract_id: TEMPLATE_ID,
            label: { en: 'Manual' },
            fields: [],
          }),
        }],
        addInjectorContract,
      });
      Object.assign(component.state, { selectedInjectorContract: TEMPLATE_ID });

      // Act
      await component.onSubmit({
        injector_contract_name: '[test] custom',
        injector_contract_domains: [],
      }, {});

      // Assert
      const input = addInjectorContract.mock.calls[0][0];
      expect(input.contract_id).toMatch(/^manual--/);
      expect(JSON.parse(input.contract_content).contract_id).toBe(input.contract_id);
    });
  });
});
