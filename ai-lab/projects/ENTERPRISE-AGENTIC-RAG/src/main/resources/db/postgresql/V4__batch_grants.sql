GRANT SELECT,INSERT,UPDATE,DELETE ON batch_job_instance,batch_job_execution,batch_job_execution_params,batch_step_execution,batch_step_execution_context,batch_job_execution_context TO copilot_app;
GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA public TO copilot_app;
