SELECT employee_id, employee_name, department_id
FROM employee
WHERE 1 = 1
/*if departmentId != null*/
  AND department_id = /*departmentId*/0
/*end*/
ORDER BY employee_id
