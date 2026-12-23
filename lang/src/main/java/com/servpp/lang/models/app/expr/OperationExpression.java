package com.servpp.lang.models.app.expr;

import com.servpp.lang.general.app.SemanticException;
import com.servpp.lang.models.IComponent;
import com.servpp.lang.models.SppCompilationUnit;
import com.servpp.lang.models.SppDomain;

/**
 * @author lidong@date 2023-11-23@version 1.0
 */
public class OperationExpression extends Expression implements IOperationExpression{

    IExpression left;
    IExpression right;
    IOperation operation;

    enum Ordering { TEXT, ENUM, DATE, INSTANT }
    Ordering ordering;
    /** Date arithmetic and equality chosen by the validator: d + q, d - q, d - d, span / q, d == d. */
    enum DateOp { PLUS, MINUS, DIFFERENCE, DIVIDE, EQUALITY }
    DateOp dateOp;
    /** The date operator works on DateTime operands (set by the validator with dateOp or ordering). */
    public boolean instant;
    public boolean isDateOrdering() {
        return ordering == Ordering.DATE;
    }

    public boolean isInstantOrdering() {
        return ordering == Ordering.INSTANT;
    }

    public boolean isDateDivision() {
        return dateOp == DateOp.DIVIDE;
    }

    int collectionDimension;
    /** Set membership x in {A, B}, desugared to x == A || x == B; the marker lets the validator check the elements. */
    public IExpression setSubject;
    public java.util.List<IExpression> setElements;
    public String setLocation;
    com.servpp.lang.models.SppField collectionPolicy;
    private com.servpp.lang.lint.RepairDiagnostic.Location operatorLocation;

    public static boolean isOrderingOperator(String operator) {
        return switch (operator) {
            case "<", "<=", ">", ">=" -> true;
            default -> false;
        };
    }

    public void setOperatorLocation(String file, int line, int column) {
        operatorLocation = new com.servpp.lang.lint.RepairDiagnostic.Location(file, line, column);
    }

    com.servpp.lang.lint.RepairDiagnostic.Location getOperatorLocation() { return operatorLocation; }

    public String getExpr() {
        return  operation.getExpr(left, right);
    }

    @Override
    public SppCompilationUnit getReturnType() {
        return returnType;
    }

    @Override
    public void check(SppDomain domain) throws SemanticException {
        operation.check(left,right);
    }

    public void setReturnType(SppCompilationUnit returnType) {
        this.returnType = returnType;
    }

    @Override
    public IExpression getLeft() {
        return left;
    }

    public void setLeft(IExpression left) {
        this.left = left;
        if(left != null){
            left.setParent(this);
        }
    }

    @Override
    public IExpression getRight() {
        return right;
    }

    public void setRight(IExpression right) {
        this.right = right;
        right.setParent(this);
    }

    @Override
    public IOperation getOperation() {
        return operation;
    }

    public void setOperation(IOperation operation) {
        this.operation = operation;
    }

    @Override
    public boolean isContains(IComponent component) {
        return left == component || right == component;
    }
}
