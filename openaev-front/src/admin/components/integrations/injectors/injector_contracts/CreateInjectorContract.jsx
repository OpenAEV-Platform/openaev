import { SmartButtonOutlined } from '@mui/icons-material';
import { List, ListItemButton, ListItemIcon, ListItemText, Step, StepLabel, Stepper } from '@mui/material';
import * as PropTypes from 'prop-types';
import { Component } from 'react';
import { connect } from 'react-redux';
import { v4 as uuid } from 'uuid';

import { addInjectorContract, searchInjectorContracts } from '../../../../../actions/InjectorContracts.ts';
import ButtonCreate from '../../../../../components/common/ButtonCreate';
import Drawer from '../../../../../components/common/Drawer';
import { buildFilter } from '../../../../../components/common/queryable/filter/FilterUtils';
import { initSorting } from '../../../../../components/common/queryable/Page';
import { buildSearchPagination } from '../../../../../components/common/queryable/QueryableUtils';
import inject18n from '../../../../../components/i18n';
import SimpleError from '../../../../../components/SimpleError';
import { parseExecutionThresholdMinutes } from '../../../../../utils/executionThreshold';
import InjectorContractCustomForm from './InjectorContractCustomForm';

const TEMPLATES_PAGE_SIZE = 1000;

class CreateInjectorContractComponent extends Component {
  constructor(props) {
    super(props);
    this.state = {
      open: false,
      activeStep: 0,
      selectedInjectorContract: null,
      templates: [],
      templatesFailed: false,
    };
    this.templatesRequest = 0;
  }

  componentWillUnmount() {
    this.templatesRequest += 1;
  }

  handleOpen() {
    this.setState({ open: true });
    this.loadTemplates();
  }

  loadTemplates() {
    const { injector } = this.props;
    this.templatesRequest += 1;
    const request = this.templatesRequest;
    const searchTemplatesPage = page => searchInjectorContracts(buildSearchPagination({
      page,
      size: TEMPLATES_PAGE_SIZE,
      sorts: initSorting('injector_contract_labels'),
      filterGroup: {
        mode: 'and',
        filters: [buildFilter('injector_contract_injectors', [injector.injector_id], 'contains')],
      },
    })).then(({ data }) => data);
    searchTemplatesPage(0)
      .then(firstPage => Promise.all(
        Array.from({ length: Math.max(firstPage.totalPages - 1, 0) }, (_, index) => searchTemplatesPage(index + 1)),
      ).then(nextPages => [firstPage, ...nextPages].flatMap(page => page.content)))
      .then(
        (templates) => {
          if (request === this.templatesRequest) {
            this.setState({ templates });
          }
        },
        () => {
          if (request === this.templatesRequest) {
            this.setState({ templatesFailed: true });
          }
        },
      );
  }

  handleClose() {
    this.templatesRequest += 1;
    this.setState({
      open: false,
      activeStep: 0,
      selectedInjectorContract: null,
      templates: [],
      templatesFailed: false,
    });
  }

  goToStep(step) {
    this.setState({ activeStep: step });
  }

  handleSelectInjectorContract(injectorContractId) {
    this.setState({
      selectedInjectorContract: injectorContractId,
      activeStep: 1,
    });
  }

  onSubmit(data, fields) {
    const { injector } = this.props;
    const { selectedInjectorContract, templates } = this.state;

    const injectorContract = templates.find(
      n => n.injector_contract_id === selectedInjectorContract,
    );

    const injectorContractContent = JSON.parse(
      injectorContract.injector_contract_content,
    );

    const contractId = `${injector.injector_name.toLowerCase()}--${uuid()}`;
    const newInjectorContractContent = {
      ...injectorContractContent,
      contract_id: contractId,
      label: { en: data.injector_contract_name },
      fields: injectorContractContent.fields.map((field) => {
        const newField = { ...field };

        if (fields[field.key]?.readOnly != null) {
          newField.readOnly = fields[field.key].readOnly;
        }

        if (fields[field.key]?.defaultValue != null) {
          newField.defaultValue
            = field.cardinality === '1'
              ? fields[field.key].defaultValue
              : [fields[field.key].defaultValue];
        }

        return newField;
      }),
    };

    const inputValues = {
      ...data,
      injector_id: injector.injector_id,
      contract_id: contractId,
      contract_labels: { en: data.injector_contract_name },
      contract_attack_patterns_external_ids:
        data.injector_contract_attack_patterns?.map(p => p.id),
      contract_content: JSON.stringify(newInjectorContractContent),
      // Empty = no contract default: the platform setting applies.
      contract_execution_threshold_minutes: parseExecutionThresholdMinutes(data.injector_contract_execution_threshold_minutes),
      contract_domains: data.injector_contract_domains.map((d) => {
        return {
          domain_id: d.domain_id,
          domain_name: d.domain_name,
          domain_color: d.domain_color,
        };
      }),
    };

    return this.props.addInjectorContract(inputValues).then((result) => {
      if (result.result) {
        if (this.props.onCreated) {
          this.props.onCreated();
        }
        this.handleClose();
      }
      return result;
    });
  }

  renderInjectorContracts() {
    const { tPick } = this.props;
    const { templates } = this.state;
    return (
      <List>
        {templates.map((injectorContract) => {
          return (
            <ListItemButton
              key={injectorContract.injector_contract_id}
              divider={true}
              onClick={this.handleSelectInjectorContract.bind(this, injectorContract.injector_contract_id)}
            >
              <ListItemIcon color="primary">
                <SmartButtonOutlined color="primary" />
              </ListItemIcon>
              <ListItemText primary={tPick(injectorContract.injector_contract_labels)} />
            </ListItemButton>
          );
        })}
      </List>
    );
  }

  render() {
    const { t } = this.props;
    const { open, activeStep, selectedInjectorContract, templates, templatesFailed } = this.state;
    return (
      <>
        <ButtonCreate onClick={this.handleOpen.bind(this)} />
        <Drawer
          open={open}
          handleClose={this.handleClose.bind(this)}
          title={t('Create a new injector contract')}
        >
          <>
            <Stepper activeStep={this.state.activeStep} style={{ marginBottom: 20 }}>
              <Step>
                <StepLabel>{t('Select the template')}</StepLabel>
              </Step>
              <Step>
                <StepLabel>{t('Create the injector contract')}</StepLabel>
              </Step>
            </Stepper>
            {activeStep === 0 && (templatesFailed ? <SimpleError /> : this.renderInjectorContracts())}
            {activeStep === 1 && (
              <InjectorContractCustomForm
                editing={false}
                onSubmit={this.onSubmit.bind(this)}
                initialValues={{ injector_contract_attack_patterns: [] }}
                handleClose={this.handleClose.bind(this)}
                contractTemplate={templates.filter(n => n.injector_contract_id === selectedInjectorContract).at(0)}
              />
            )}
          </>
        </Drawer>
      </>
    );
  }
}

CreateInjectorContractComponent.propTypes = {
  t: PropTypes.func,
  injector: PropTypes.object,
  killChainPhasesMap: PropTypes.object,
  attackPatternsMap: PropTypes.object,
  addInjectorContract: PropTypes.func,
  onCreated: PropTypes.func,
};

const CreateInjectorContract = connect(null, { addInjectorContract })(inject18n(CreateInjectorContractComponent));

export default CreateInjectorContract;
